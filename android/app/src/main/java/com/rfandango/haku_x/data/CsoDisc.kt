package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.rfandango.haku_x.R
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.Locale

/** Exposes the logical DVD to both the library and the emulator as a seekable file. */
internal object CsoDisc {
  private val numbered = Regex("(.+)\\.([1-9][0-9]*)\\.cso", RegexOption.IGNORE_CASE)

  fun isCso(name: String) = name.endsWith(".cso", true)

  fun firstPartForContinuation(name: String): String? = numbered.matchEntire(name)?.let {
    if (it.groupValues[2] == "1") null else "${it.groupValues[1].lowercase(Locale.ROOT)}.1.cso"
  }

  private fun parts(context: Context, doc: GameDocuments.Doc): List<GameDocuments.Doc> {
    val match = numbered.matchEntire(doc.name) ?: return listOf(doc)
    val stem = match.groupValues[1]
    val uri = GameDocuments.withTreeGrant(context, doc.uri)
    val parent = if (uri.scheme == "file") {
      File(uri.path.orEmpty()).parentFile?.let(Uri::fromFile)
    } else if (DocumentsContract.isTreeUri(uri)) {
      val id = DocumentsContract.getDocumentId(uri)
      val parentId = id.substringBeforeLast('/', id.substringBefore(':') + ":")
      DocumentsContract.buildDocumentUriUsingTree(uri, parentId)
    } else null
    // A single .1.cso can also be a complete image made by xdvdfs.
    if (parent == null) return listOf(doc)
    val siblings = GameDocuments.children(context, parent).mapNotNull { item ->
      val candidate = numbered.matchEntire(item.name)
      if (item.directory || candidate == null || !candidate.groupValues[1].equals(stem, true)) null
      else (candidate.groupValues[2].toIntOrNull()
        ?: throw IOException(context.getString(R.string.cso_invalid_image, doc.name))) to item
    }.sortedBy { it.first }
    if (siblings.isEmpty()) return listOf(doc)
    for ((i, pair) in siblings.withIndex()) {
      if (pair.first < i + 1) throw IOException(context.getString(R.string.cso_invalid_image, doc.name))
      if (pair.first != i + 1) throw IOException(context.getString(R.string.cso_missing_part, "$stem.${i + 1}.cso"))
    }
    return siblings.map { it.second }
  }

  fun open(context: Context, doc: GameDocuments.Doc): ParcelFileDescriptor {
    val files = parts(context, doc)
    val streams = ArrayList<ParcelFileDescriptor.AutoCloseInputStream>()
    var image: CsoImage? = null
    var io: HandlerThread? = null
    try {
      for (part in files) streams += ParcelFileDescriptor.AutoCloseInputStream(GameSources.openRaw(context, part.uri))
      val disc = CsoImage(streams.map { it.channel })
      image = disc
      val thread = HandlerThread("boxforever-cso-io").apply { start() }
      io = thread
      val callback = object : ProxyFileDescriptorCallback() {
        override fun onGetSize() = disc.length

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
          disc.read(offset, size, data)
        } catch (error: IOException) {
          Log.e("hakuX-source", "CSO read failed in ${doc.name} at $offset", error)
          throw ErrnoException("CSO read", OsConstants.EIO, error)
        }

        override fun onRelease() {
          disc.close()
          streams.forEach { runCatching { it.close() } }
          thread.quitSafely()
        }
      }
      return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
    } catch (error: Exception) {
      image?.close()
      streams.forEach { runCatching { it.close() } }
      io?.quitSafely()
      val message = if (error is EOFException && numbered.matches(doc.name)) {
        context.getString(R.string.cso_incomplete_image, doc.name)
      } else context.getString(R.string.cso_invalid_image, doc.name)
      throw IOException(message, error)
    }
  }
}
