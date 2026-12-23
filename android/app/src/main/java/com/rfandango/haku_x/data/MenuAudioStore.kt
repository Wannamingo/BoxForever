package com.rfandango.haku_x.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

internal class MenuAudioStore(private val context: Context) {
  val preferences = context.getSharedPreferences("menu_audio", Context.MODE_PRIVATE)
  private val directory get() = File(context.noBackupFilesDir, "menu_music")

  var musicEnabled: Boolean
    get() = preferences.getBoolean("music", false)
    set(value) { preferences.edit().putBoolean("music", value).apply() }

  var soundsEnabled: Boolean
    get() = preferences.getBoolean("sounds", false)
    set(value) { preferences.edit().putBoolean("sounds", value).apply() }

  var selected: String?
    get() = preferences.getString("track", null)
    set(value) { preferences.edit().putString("track", value).apply() }

  fun tracks(): List<String> = directory.listFiles().orEmpty()
    .filter { it.isFile && it.extension.equals("mp3", ignoreCase = true) }
    .map { it.name }
    .sortedBy { it.lowercase() }

  fun selectedFile(): File? = fileForTrack(selected)

  fun fileForTrack(name: String?): File? = name?.let {
    File(directory, it).takeIf { file ->
      file.name == it && file.parentFile == directory &&
        file.extension.equals("mp3", ignoreCase = true) && file.isFile
    }
  }

  @Synchronized
  fun importTrack(uri: Uri): String {
    val resolver = context.contentResolver
    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
      ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    val stem = displayName.orEmpty().substringBeforeLast('.', displayName.orEmpty())
      .replace(Regex("""[\p{Cntrl}/\\]"""), "_").trim().take(55).ifBlank { "Track" }
    if (!directory.exists() && !directory.mkdirs()) throw IOException("Music directory unavailable")
    val temporary = File.createTempFile("import-", ".tmp", directory)
    try {
      val input = resolver.openInputStream(uri) ?: throw IOException("Music file unavailable")
      input.use { source -> temporary.outputStream().use { source.copyTo(it) } }
      val extractor = MediaExtractor()
      try {
        extractor.setDataSource(temporary.absolutePath)
        if ((0 until extractor.trackCount).none { index ->
            extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_MPEG
          }) throw IOException("Expected MP3")
      } finally {
        extractor.release()
      }
      var number = 1
      var target = File(directory, "$stem.mp3")
      while (target.exists()) target = File(directory, "$stem (${++number}).mp3")
      if (!temporary.renameTo(target)) throw IOException("Could not save music")
      return target.name
    } finally {
      temporary.delete()
    }
  }

  @Synchronized
  fun removeTrack(name: String): Boolean {
    val file = File(directory, name)
    if (file.parentFile != directory || !file.delete()) return false
    if (selected == name) selected = null
    return true
  }
}
