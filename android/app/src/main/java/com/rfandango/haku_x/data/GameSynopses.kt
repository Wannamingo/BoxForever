package com.rfandango.haku_x.data

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Downloads the community synopsis catalogue once and indexes its regional lists by Title ID. */
internal object GameSynopses {
  private const val SOURCE = "https://raw.githubusercontent.com/jazzycian/XBMC4Gamers-Synopsis-Information/" +
    "8a3504984ebb0534dc667276b0bbbb6b89ebc9b4/Xbox%20Games%20Synopsis.zip"
  private const val SHA256 = "abe5ccd4104366c6769a9761bdf08a4cc751acd3c1631a5b0a4b259c00a3486d"
  private const val ARCHIVE_BYTES = 3_074_413
  private val sources = listOf("NTSC Xbox/NTSC.xml", "PAL Xbox/PAL.xml", "JAP Xbox/JPN.xml")
  private val guard = Mutex()
  data class Entry(val overview: String, val genre: String)
  private var indexed: Map<Long, Entry>? = null

  suspend fun load(cacheDir: File): Map<Long, Entry> = withContext(Dispatchers.IO) {
    guard.withLock {
      indexed?.let { return@withLock it }
      runCatching {
        val archive = File(cacheDir, "xbox-synopses-v1.zip")
        val result = if (valid(archive)) read(archive) else download(archive)
        indexed = result
        result
      }.getOrDefault(emptyMap())
    }
  }

  private fun valid(file: File): Boolean {
    if (file.length() != ARCHIVE_BYTES.toLong()) return false
    val hash = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val bytes = ByteArray(8192)
      while (true) {
        val count = input.read(bytes)
        if (count < 0) break
        hash.update(bytes, 0, count)
      }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }.equals(SHA256, ignoreCase = true)
  }

  private fun download(archive: File): Map<Long, Entry> {
    val pending = File.createTempFile("xbox-synopses-", ".tmp", archive.parentFile)
    val connection = URL(SOURCE).openConnection() as HttpURLConnection
    connection.connectTimeout = 4000
    connection.readTimeout = 5000
    connection.instanceFollowRedirects = false
    try {
      check(connection.responseCode == HttpURLConnection.HTTP_OK)
      connection.inputStream.use { input ->
        pending.outputStream().use { output ->
          val bytes = ByteArray(8192)
          var total = 0
          while (true) {
            val count = input.read(bytes)
            if (count < 0) break
            total += count
            check(total <= ARCHIVE_BYTES)
            output.write(bytes, 0, count)
          }
        }
      }
      check(valid(pending))
      return read(pending).also { pending.renameTo(archive) }
    } finally {
      connection.disconnect()
      pending.delete()
    }
  }

  private fun read(archive: File): Map<Long, Entry> = buildMap {
    ZipFile(archive).use { zip ->
      for (source in sources) {
        val entry = checkNotNull(zip.getEntry("Xbox Games Synopsis/$source"))
        zip.getInputStream(entry).use { input ->
          val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(input, null)
          }
          var title = ""
          var description = ""
          var genre = ""
          while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) when {
              parser.depth == 2 && parser.name == "synopsis" -> { title = ""; description = ""; genre = "" }
              parser.depth == 3 && parser.name == "titleid" -> title = parser.nextText()
              parser.depth == 3 && parser.name == "genre" -> genre = parser.nextText().trim()
              parser.depth == 3 && parser.name == "overview" -> description = parser.nextText().trim()
            }
            if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 2 && parser.name == "synopsis" &&
              description.isNotBlank()) {
              TITLE_ID.findAll(title).forEach { match -> putIfAbsent(match.value.toLong(16), Entry(description, genre)) }
            }
          }
        }
      }
    }
  }

  private val TITLE_ID = Regex("(?i)(?<![0-9a-f])[0-9a-f]{8}(?![0-9a-f])")
}
