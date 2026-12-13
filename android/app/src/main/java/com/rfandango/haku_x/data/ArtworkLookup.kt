package com.rfandango.haku_x.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A new edition path is allowed only after both files at the preceding path returned 404. */
internal object ArtworkLookup {
  sealed interface Result<out T> {
    data class Found<T>(val value: T) : Result<T>
    data object NotFound : Result<Nothing>
    data object Unavailable : Result<Nothing>
  }

  fun <T> download(catalog: String, paths: List<String>, decode: (HttpURLConnection) -> T?): Result<T> {
    if (paths.isEmpty()) return Result.Unavailable
    try {
      for (path in paths) {
        var notFound = 0
        for (file in listOf("cover_front_thumbnail.jpg", "cover_front.jpg")) {
          val connection = URL("$catalog/$path/$file").openConnection() as HttpURLConnection
          connection.connectTimeout = 4000
          connection.readTimeout = 5000
          connection.instanceFollowRedirects = false
          try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) {
              notFound++
              continue
            }
            if (status != HttpURLConnection.HTTP_OK) return Result.Unavailable
            if (!connection.contentType.orEmpty().startsWith("image/jpeg")) continue
            val value = decode(connection) ?: continue
            return Result.Found(value)
          } finally {
            connection.disconnect()
          }
        }
        if (notFound != 2) return Result.Unavailable
      }
      return Result.NotFound
    } catch (_: IOException) {
      return Result.Unavailable
    }
  }
}
