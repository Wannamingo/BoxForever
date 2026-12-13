package com.rfandango.haku_x.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.core.content.edit
import com.rfandango.haku_x.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal enum class LibraryView(val id: String) {
  COVERS("covers"), SHOWCASE("showcase"), LIST("list"), BOXES("boxes"), PERSPECTIVE("perspective"),
  // Arc replaces List and details in place, including in older backups.
  ARC("details"), REEL("reel");

  val isDrum get() = this == ARC || this == REEL

  val isCoverGrid get() = this == COVERS || this == SHOWCASE
}

internal enum class LibraryLaunchMode(val id: String, val labelRes: Int) {
  ASK("ask", R.string.library_launch_mode_ask),
  RESUME("resume", R.string.library_launch_mode_resume),
  START("start", R.string.library_launch_mode_start);

  companion object {
    fun read(id: String?, legacyAsk: Boolean) = entries.firstOrNull { it.id == id }
      ?: if (legacyAsk) ASK else START
  }
}

internal data class LibraryPosition(
  val game: String,
  val filter: String,
  val collection: String?,
  val query: String,
  val anchor: String?,
  val offset: Int,
  val keyboard: Boolean,
)

/** UI-only preferences and bounded, app-owned cover copies; never writes to game folders. */
class LibraryPresentation(private val context: Context) {
  private val prefs = context.getSharedPreferences("library_ui", Context.MODE_PRIVATE)
  internal var view: LibraryView
    get() {
      val selection = prefs.getString("view", null)
      if (selection == "discs") return LibraryView.BOXES
      return LibraryView.entries.firstOrNull { it.id == selection }
        ?: if (prefs.getBoolean("covers", true)) LibraryView.COVERS else LibraryView.LIST
    }
    set(value) {
      prefs.edit {
        putString("view", value.id)
        if (value == LibraryView.LIST || value == LibraryView.COVERS) putBoolean("covers", value == LibraryView.COVERS)
      }
    }
  var coverSize: Int
    get() = prefs.getInt("cover_size", 1).coerceIn(0, 2)
    set(value) { prefs.edit { putInt("cover_size", value.coerceIn(0, 2)) } }
  internal var carouselCoverSize: Int
    get() = prefs.getInt(CAROUSEL_COVER_SIZE, 1).coerceIn(0, 2)
    set(value) { prefs.edit { putInt(CAROUSEL_COVER_SIZE, value.coerceIn(0, 2)) } }
  internal var compactLibraryBar: Boolean
    get() = prefs.getBoolean(COMPACT_LIBRARY_BAR, true)
    set(value) { prefs.edit { putBoolean(COMPACT_LIBRARY_BAR, value) } }
  internal var libraryHaptics: Boolean
    get() = prefs.getBoolean(LIBRARY_HAPTICS, true)
    set(value) { prefs.edit { putBoolean(LIBRARY_HAPTICS, value) } }
  internal var launchMode: LibraryLaunchMode
    get() {
      val values = prefs.all
      return LibraryLaunchMode.read(values[LAUNCH_MODE] as? String, values[ASK_ON_LAUNCH] as? Boolean ?: true)
    }
    set(value) {
      prefs.edit {
        putString(LAUNCH_MODE, value.id)
        putBoolean(ASK_ON_LAUNCH, value != LibraryLaunchMode.START)
      }
    }
  val recent: List<String> get() = runCatching {
    val array = JSONArray(prefs.getString("recent", "[]"))
    (0 until minOf(array.length(), 12)).map { array.getString(it) }
  }.getOrDefault(emptyList())
  fun record(uri: String) { prefs.edit { putString("recent", JSONArray(RecentGames.record(recent, uri)).toString()) } }

  internal fun rememberPosition(position: LibraryPosition) {
    val value = JSONObject().put("game", position.game).put("filter", position.filter)
      .put("collection", position.collection).put("query", position.query)
      .put("anchor", position.anchor).put("offset", position.offset).put("keyboard", position.keyboard)
    prefs.edit { putString("return_position", value.toString()) }
  }

  internal fun returnPosition(game: String): LibraryPosition? {
    val raw = prefs.getString("return_position", null) ?: return null
    return runCatching {
      val value = JSONObject(raw)
      if (value.getString("game") != game) return null
      LibraryPosition(game, value.getString("filter"), value.optString("collection").ifEmpty { null },
        value.optString("query"), value.optString("anchor").ifEmpty { null }, value.optInt("offset").coerceAtLeast(0),
        value.optBoolean("keyboard"))
    }.getOrNull()
  }

  fun coverFile(game: Game, disc: DiscInfo?): File {
    val key = if (disc != null && disc.titleId != 0L) "${disc.titleId}.${disc.version}" else game.uri.toString()
    val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    return File(context.filesDir, "covers/$name.jpg")
  }

  internal fun customCover(game: Game, disc: DiscInfo?): File? =
    coverFile(game, disc).takeIf { it.isFile } ?: coverFile(game, null).takeIf { it.isFile }

  internal fun clearCustomCover(game: Game, disc: DiscInfo?) {
    val files = if (disc == null) listOf(coverFile(game, null))
      else listOf(coverFile(game, disc), coverFile(game, null))
    for (file in files.distinct()) {
      AtomicFile(file).delete()
      if (file.exists()) throw IOException("Could not remove custom cover")
    }
  }

  fun importCover(game: Game, disc: DiscInfo?, uri: Uri) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth !in 1..16384 || bounds.outHeight !in 1..16384 || bounds.outWidth.toLong() * bounds.outHeight > 100_000_000)
      throw IOException("Invalid image dimensions")
    val options = BitmapFactory.Options().apply { inSampleSize = 1 }
    while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 768)
      options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
      ?: throw IOException("Unreadable cover")
    try {
      val file = coverFile(game, disc)
      file.parentFile!!.mkdirs()
      val atomic = AtomicFile(file)
      val output = atomic.startWrite()
      try {
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) throw IOException("Could not store cover")
        atomic.finishWrite(output)
      } catch (e: Exception) { atomic.failWrite(output); throw e }
    } finally { bitmap.recycle() }
  }

  internal companion object {
    const val ASK_ON_LAUNCH = "ask_on_launch"
    const val LAUNCH_MODE = "launch_mode"
    const val CAROUSEL_COVER_SIZE = "carousel_cover_size"
    const val COMPACT_LIBRARY_BAR = "compact_library_bar"
    const val LIBRARY_HAPTICS = "library_haptics"
  }
}
