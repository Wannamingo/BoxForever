package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.rfandango.haku_x.R
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.CancellationException

internal data class NetworkBoot(
  val titleId: Long,
  val revision: Long,
  val regions: Int,
  val length: Long,
  val imageToken: String,
) {
  val key get() = GameOverrides.gameKey(titleId, revision, null)
  fun encode() = "$titleId:$revision:$regions:$length:$imageToken"
  fun expects(version: NetworkImageVersion): Boolean =
    version.size == length && NetworkFolders.digest(version.identity) == imageToken

  companion object {
    fun decode(encoded: String?): NetworkBoot? {
      val fields = encoded?.split(':', limit = 5) ?: return null
      if (fields.size != 5) return null
      return NetworkBoot(fields[0].toLongOrNull() ?: return null, fields[1].toLongOrNull() ?: return null,
        fields[2].toIntOrNull() ?: return null, fields[3].toLongOrNull() ?: return null, fields[4])
    }
  }
}

internal object NetworkDisc {
  private const val TAG = "hakuX-net-disc"
  private const val SCAN_LIMIT = 25_000
  private const val CACHE_BYTES = 16 * 1024 * 1024
  private const val METADATA_CACHE_BYTES = 1024 * 1024
  // The Host caps each HTTP Range response at 1 MiB, or four 256 KiB cache blocks.
  private const val HOST_READ_AHEAD_BLOCKS = 4

  fun checkFolder(folder: NetworkFolder, user: String, password: String) {
    when (folder.kind) {
      NetworkFolderKind.SMB -> SmbTree(folder, NetworkLogin(user, password.toCharArray())).use { it.checkFolder() }
      NetworkFolderKind.HTTP -> HttpRangeImage(folder.address).close()
      NetworkFolderKind.HOST -> BoxForeverHost.catalog(folder)
    }
  }

  fun available(context: Context, root: Uri): Boolean = runCatching {
    val store = NetworkFolders(context)
    val folder = store.find(root) ?: return false
    when (folder.kind) {
      NetworkFolderKind.SMB -> SmbTree(folder, store.login(folder)).use { it.checkFolder() }
      NetworkFolderKind.HTTP -> HttpRangeImage(folder.address).close()
      NetworkFolderKind.HOST -> BoxForeverHost.catalog(folder)
    }
    true
  }.getOrDefault(false)

  /** One connection per SMB folder scan. A failed scan leaves its previously indexed cards intact. */
  fun scan(context: Context, root: Uri, checkActive: () -> Unit, onGames: (List<Game>) -> Unit): Boolean {
    try {
      val store = NetworkFolders(context)
      val folder = store.find(root) ?: return false
      if (folder.kind == NetworkFolderKind.HOST) {
        val games = BoxForeverHost.catalog(folder).map { image ->
          checkActive()
          Game(GameScanner.fileTitle(image.name), folder.game(listOf(image.segment)), image.name, image.size, root,
            modified = image.version.take(15).toLong(16))
        }
        onGames(games)
        return true
      }
      if (folder.kind == NetworkFolderKind.HTTP) {
        HttpRangeImage(folder.address).use { image ->
          val name = folder.address.path.substringAfterLast('/')
          val uri = folder.game(listOf(name))
          onGames(listOf(Game(GameScanner.fileTitle(name), uri, name, image.version.size, root,
            modified = image.version.identity.hashCode().toLong())))
        }
        return true
      }
      val pending = ArrayDeque<List<String>>()
      pending.add(emptyList())
      var seen = 0
      SmbTree(folder, store.login(folder)).use { tree ->
        while (pending.isNotEmpty()) {
          checkActive()
          val path = pending.removeLast()
          val batch = mutableListOf<Game>()
          tree.entries(path) { entry ->
            checkActive()
            if (++seen > SCAN_LIMIT) throw IOException("SMB scan limit")
            val child = path + entry.name
            if (entry.directory) {
              if (child.size < 64) pending.add(child)
            } else if (entry.size > 0 && NetworkFolders.imageName(entry.name)) {
              val name = child.joinToString("/")
              batch += Game(GameScanner.fileTitle(name), folder.game(child), name, entry.size, root, modified = entry.modified)
            }
          }
          if (batch.isNotEmpty()) onGames(batch)
        }
      }
      return true
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      Log.i(TAG, "Network folder scan incomplete")
      return false
    }
  }

  fun verify(context: Context, uri: Uri): NetworkBoot {
    val (fd, version) = descriptor(context, uri, null, null)
    return XboxDisc.readNetwork(fd) { disc ->
      disc.titleId.takeIf { id -> id != 0L }?.let { id ->
        NetworkBoot(id, disc.version, disc.regions, version.size, NetworkFolders.digest(version.identity))
      }
    } ?: throw IOException(context.getString(R.string.network_disc_invalid_xiso))
  }

  fun open(context: Context, uri: Uri, expected: NetworkBoot? = null,
    fail: ((Boolean) -> Unit)? = null): ParcelFileDescriptor = descriptor(context, uri, expected, fail).first

  private fun descriptor(context: Context, uri: Uri, expected: NetworkBoot?, fail: ((Boolean) -> Unit)?):
    Pair<ParcelFileDescriptor, NetworkImageVersion> {
    var network: NetworkImage? = null
    var io: HandlerThread? = null
    try {
      val store = NetworkFolders(context)
      val folder = store.find(uri) ?: throw IOException()
      val path = uri.pathSegments
      if (path.isEmpty() || !NetworkFolders.imageName(path.last())) throw NetworkImageProtocolError()
      if (folder.kind == NetworkFolderKind.HTTP && path != listOf(folder.address.path.substringAfterLast('/'))) {
        throw NetworkImageProtocolError()
      }
      val connect = {
        when (folder.kind) {
          NetworkFolderKind.HTTP -> HttpRangeImage(folder.address)
          NetworkFolderKind.HOST -> BoxForeverHost.open(folder, path)
          NetworkFolderKind.SMB -> {
            val tree = try { SmbTree(folder, store.login(folder)) }
            catch (_: Exception) { throw IOException("SMB image unavailable") }
            try { tree.image(path) }
            catch (_: Exception) {
              runCatching { tree.close() }
              throw IOException("SMB image unavailable")
            }
          }
        }
      }
      val limit = if (fail == null) METADATA_CACHE_BYTES else CACHE_BYTES
      val readAhead = if (fail != null && folder.kind == NetworkFolderKind.HOST) HOST_READ_AHEAD_BLOCKS else 0
      val image = NetworkImage(connect, cacheBytes = limit, readAheadBlocks = readAhead)
      network = image
      if (expected != null && !expected.expects(image.version)) throw NetworkImageChanged()
      val thread = HandlerThread("boxforever-network-disc").apply { start() }
      io = thread
      var nextLog = 0L
      var failureReported = false
      fun metrics(event: String) {
        if (fail == null) return
        Log.i(TAG, "${folder.kind} $event: cache=${image.peakCacheBytes}/$limit fetched=${image.fetchedBytes}" +
          " reconnects=${image.reconnects} ${image.latencySummary()}")
      }
      val callback = object : ProxyFileDescriptorCallback() {
        override fun onGetSize() = image.length

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
          image.read(offset, size, data).also {
            if (image.fetchedBytes >= nextLog) {
              nextLog = image.fetchedBytes + 4 * 1024 * 1024
              metrics("read")
            }
          }
        } catch (error: IOException) {
          if (!failureReported) {
            failureReported = true
            metrics("closed after read error")
            fail?.invoke(error is NetworkImageChanged)
          }
          throw ErrnoException("network disc read", OsConstants.EIO)
        }

        override fun onRelease() {
          metrics("released")
          image.close()
          thread.quitSafely()
        }
      }
      val fd = context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
      return fd to image.version
    } catch (error: Exception) {
      network?.close()
      io?.quitSafely()
      if (error is NetworkImageChanged) throw error
      val message = if (error is NetworkImageProtocolError)
        R.string.network_disc_bad_response else R.string.network_disc_unavailable
      throw IOException(context.getString(message))
    }
  }
}
