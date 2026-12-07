package com.rfandango.haku_x.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** xdb identifies original Xbox media by the publisher bytes and title number. */
internal object LibraryArtwork {
  private const val CATALOG = "https://raw.githubusercontent.com/xemu-project/xdb/d83d221eb2eea51a6d1d8b60cccff70f1056e6a4/titles"
  private const val CACHE_DIRECTORY = "cover-art-v1"
  private const val MAX_DOWNLOAD = 4 * 1024 * 1024
  private const val THUMBNAIL_SIZE = 512
  private const val CACHE_COUNT = 192
  private val coverFiles = listOf("cover_front_thumbnail.jpg", "cover_front.jpg")
  private val cacheLocks = Array(16) { Mutex() }
  @OptIn(ExperimentalCoroutinesApi::class)
  private val worker = Dispatchers.IO.limitedParallelism(2)

  fun catalogDirectory(titleId: Long): String? {
    if (titleId !in 1..0xffff_ffffL) return null
    val first = (titleId shr 24).toInt().toChar()
    val second = ((titleId shr 16).toInt() and 0xff).toChar()
    if (first !in 'A'..'Z' || second !in 'A'..'Z') return null
    return String.format(Locale.ROOT, "%c%c/%03d", first, second, titleId and 0xffffL)
  }

  // Use artwork from a regional edition when the catalog lacks the original title ID.
  internal fun artworkTitleId(titleId: Long): Long = when (titleId) {
    0x54430001L -> 0x4d53002dL // Dead or Alive 3
    0x5655001aL -> 0x564e0006L // Baldur's Gate: Dark Alliance
    0x4541002eL -> 0x4541002aL // Freedom Fighters
    else -> titleId
  }

  internal fun missingMarker(directory: File, titleId: Long): File {
    val artworkId = artworkTitleId(titleId)
    val suffix = if (artworkId == titleId) "" else "-${artworkId.toString(16)}"
    return File(directory, "${titleId.toString(16)}$suffix.missing")
  }

  suspend fun retry(cacheRoot: File, titleId: Long): Boolean {
    val bitmap = load(cacheRoot, titleId, force = true) ?: return false
    bitmap.recycle()
    return true
  }

  suspend fun load(cacheRoot: File, titleId: Long): Bitmap? = load(cacheRoot, titleId, force = false)

  private suspend fun load(cacheRoot: File, titleId: Long, force: Boolean): Bitmap? {
    val artworkId = artworkTitleId(titleId)
    val path = catalogDirectory(artworkId) ?: return null
    return withContext(worker) {
      cacheLocks[titleId.hashCode() and (cacheLocks.size - 1)].withLock {
        runCatching {
          val directory = File(cacheRoot, CACHE_DIRECTORY).apply { mkdirs() }
          val id = titleId.toString(16)
          val cached = File(directory, "$id.jpg")
          if (!force && cached.isFile) {
            BitmapFactory.decodeFile(cached.path)?.let {
              cached.setLastModified(System.currentTimeMillis())
              return@runCatching it
            }
          }
          val oldMissing = File(directory, "$id.missing")
          val missing = missingMarker(directory, titleId)
          if (force) missing.delete()
          if (missing.isFile && !force) return@runCatching null
          var notFound = 0
          for (file in coverFiles) {
            val connection = URL("$CATALOG/$path/$file").openConnection() as HttpURLConnection
            connection.connectTimeout = 4000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false
            try {
              val status = connection.responseCode
              if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                notFound++
                continue
              }
              if (status != HttpURLConnection.HTTP_OK) return@runCatching null
              if (!connection.contentType.orEmpty().startsWith("image/jpeg")) continue
              val bitmap = downloadThumbnail(connection, cached) ?: continue
              missing.delete()
              if (oldMissing != missing) oldMissing.delete()
              trim(directory)
              return@runCatching bitmap
            } finally {
              connection.disconnect()
            }
          }
          if (notFound == coverFiles.size) {
            missing.createNewFile()
            trim(directory)
          }
          null
        }.getOrNull()
      }
    }
  }

  /** Copies downloaded JPEGs into a fresh user-selected folder. Returns the number copied. */
  fun export(context: Context, tree: Uri, folderName: String): Int {
    val covers = File(context.cacheDir, CACHE_DIRECTORY).listFiles { file ->
      file.isFile && file.extension == "jpg"
    }.orEmpty()
    if (covers.isEmpty()) return 0
    val root = requireNotNull(DocumentFile.fromTreeUri(context, tree))
    val target = checkNotNull(root.createDirectory(folderName))
    var copied = 0
    try {
      for (cover in covers.sortedBy(File::getName)) {
        // The cache can evict a cover while the export is running.
        val input = runCatching { cover.inputStream() }.getOrNull() ?: continue
        input.use {
          val document = checkNotNull(target.createFile("image/jpeg", cover.nameWithoutExtension))
          checkNotNull(context.contentResolver.openOutputStream(document.uri)).use { output -> input.copyTo(output) }
          copied++
        }
      }
      return copied
    } catch (e: Exception) {
      runCatching { target.delete() }
      throw e
    } finally {
      if (copied == 0) runCatching { target.delete() }
    }
  }

  private fun downloadThumbnail(connection: HttpURLConnection, cached: File): Bitmap? {
    val encoded = File.createTempFile("download-", ".tmp", cached.parentFile)
    try {
      connection.inputStream.use { input ->
        encoded.outputStream().use { out ->
          val chunk = ByteArray(8192)
          var total = 0
          while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            total += count
            check(total <= MAX_DOWNLOAD)
            out.write(chunk, 0, count)
          }
        }
      }
      val bitmap = decodeThumbnail(encoded) ?: return null
      try {
        encoded.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)) }
        check(encoded.renameTo(cached))
      } catch (e: Exception) {
        bitmap.recycle()
        throw e
      }
      return bitmap
    } finally {
      encoded.delete()
    }
  }

  private fun decodeThumbnail(file: File): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth !in 1..4096 || bounds.outHeight !in 1..4096) return null
    val size = maxOf(bounds.outWidth, bounds.outHeight)
    val options = BitmapFactory.Options().apply { inSampleSize = 1 }
    while (size / (2 * options.inSampleSize) >= THUMBNAIL_SIZE) options.inSampleSize *= 2
    val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
    val edge = maxOf(bitmap.width, bitmap.height)
    if (edge <= THUMBNAIL_SIZE) return bitmap
    return Bitmap.createScaledBitmap(bitmap, (bitmap.width * THUMBNAIL_SIZE / edge).coerceAtLeast(1),
      (bitmap.height * THUMBNAIL_SIZE / edge).coerceAtLeast(1), true).also { bitmap.recycle() }
  }

  @Synchronized private fun trim(directory: File) {
    directory.listFiles { file -> file.extension == "jpg" || file.extension == "missing" }
      ?.sortedByDescending(File::lastModified)?.drop(CACHE_COUNT)?.forEach { it.delete() }
  }
}
