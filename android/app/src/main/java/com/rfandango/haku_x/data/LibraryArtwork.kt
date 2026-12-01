package com.rfandango.haku_x.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** xdb identifies original Xbox media by the publisher bytes and title number. */
internal object LibraryArtwork {
  private const val CATALOG = "https://raw.githubusercontent.com/xemu-project/xdb/d83d221eb2eea51a6d1d8b60cccff70f1056e6a4/titles"
  private const val MAX_DOWNLOAD = 4 * 1024 * 1024
  private const val THUMBNAIL_SIZE = 512
  private const val CACHE_COUNT = 192
  private val coverFiles = listOf("cover_front_thumbnail.jpg", "cover_front.jpg")
  @OptIn(ExperimentalCoroutinesApi::class)
  private val worker = Dispatchers.IO.limitedParallelism(2)

  fun catalogDirectory(titleId: Long): String? {
    if (titleId !in 1..0xffff_ffffL) return null
    val first = (titleId shr 24).toInt().toChar()
    val second = ((titleId shr 16).toInt() and 0xff).toChar()
    if (first !in 'A'..'Z' || second !in 'A'..'Z') return null
    return String.format(Locale.ROOT, "%c%c/%03d", first, second, titleId and 0xffffL)
  }

  suspend fun load(cacheRoot: File, titleId: Long): Bitmap? {
    val path = catalogDirectory(titleId) ?: return null
    return withContext(worker) {
      runCatching {
        val directory = File(cacheRoot, "cover-art-v1").apply { mkdirs() }
        val id = titleId.toString(16)
        val cached = File(directory, "$id.jpg")
        if (cached.isFile) {
          BitmapFactory.decodeFile(cached.path)?.let {
            cached.setLastModified(System.currentTimeMillis())
            return@runCatching it
          }
        }
        val missing = File(directory, "$id.missing")
        if (missing.isFile) return@runCatching null
        for (file in coverFiles) {
          val connection = URL("$CATALOG/$path/$file").openConnection() as HttpURLConnection
          connection.connectTimeout = 4000
          connection.readTimeout = 5000
          connection.instanceFollowRedirects = false
          try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) continue
            if (status != HttpURLConnection.HTTP_OK) return@runCatching null
            if (!connection.contentType.orEmpty().startsWith("image/jpeg")) continue
            val bitmap = downloadThumbnail(connection, cached) ?: continue
            trim(directory)
            return@runCatching bitmap
          } finally {
            connection.disconnect()
          }
        }
        missing.createNewFile()
        trim(directory)
        null
      }.getOrNull()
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
      encoded.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it)) }
      encoded.renameTo(cached)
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
