package com.rfandango.haku_x.data

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.net.Uri
import com.rfandango.haku_x.LauncherActivity
import com.rfandango.haku_x.R
import org.json.JSONObject
import java.security.MessageDigest

internal class GameShortcuts(private val context: Context) {
  enum class Result { REQUESTED, UPDATED, UNSUPPORTED, FAILED }
  data class Entry(val game: Game, val titleId: Long, val version: Long, val regions: Int) {
    fun matches(info: DiscInfo): Boolean = titleId == 0L ||
      titleId == info.titleId && version == info.version && regions == info.regions
  }

  private val prefs = context.getSharedPreferences("game_shortcuts", Context.MODE_PRIVATE)

  fun pin(game: Game, disc: DiscInfo?, image: Bitmap?): Result = runCatching {
    val manager = context.getSystemService(ShortcutManager::class.java) ?: return Result.UNSUPPORTED
    if (!manager.isRequestPinShortcutSupported) return Result.UNSUPPORTED
    val gameKey = GameOverrides.gameKey(disc?.titleId ?: 0L, disc?.version ?: 0L, game.relativePath)
    val sourceKey = if (disc == null || disc.titleId == 0L) game.uri.toString() else "$gameKey/${disc.regions}"
    val id = MessageDigest.getInstance("SHA-256").digest(sourceKey.toByteArray()).take(16)
      .joinToString("") { "%02x".format(it) }
    val record = JSONObject()
      .put("title", game.title).put("uri", game.uri.toString()).put("path", game.relativePath)
      .put("folder", game.folder.toString()).put("kind", game.kind.name).put("size", game.sizeBytes)
      .put("modified", game.modified).put("id", disc?.titleId ?: 0).put("version", disc?.version ?: 0)
      .put("regions", disc?.regions ?: 0)
    if (!prefs.edit().putString(id, record.toString()).commit()) return Result.FAILED
    val target = Intent(context, LauncherActivity::class.java).setAction(ACTION)
      .setData(Uri.Builder().scheme("boxforever-shortcut").authority("game").appendPath(id).build())
    val label = game.title.trim().ifEmpty { context.getString(R.string.app_name) }
    val icon = image?.let(Icon::createWithBitmap) ?: Icon.createWithResource(context, R.drawable.bf_library_icon)
    val info = ShortcutInfo.Builder(context, id).setShortLabel(label.take(32)).setLongLabel(label.take(80))
      .setIcon(icon).setIntent(target).build()
    val update = manager.pinnedShortcuts.any { it.id == id }
    val ok = if (update) manager.updateShortcuts(listOf(info)) else manager.requestPinShortcut(info, null)
    if (!ok) Result.FAILED else if (update) Result.UPDATED else Result.REQUESTED
  }.getOrDefault(Result.FAILED)

  fun read(intent: Intent): Entry? = runCatching {
    val id = intent.data?.lastPathSegment?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: return null
    val record = JSONObject(prefs.getString(id, null) ?: return null)
    val game = Game(record.getString("title"), Uri.parse(record.getString("uri")), record.getString("path"),
      record.getLong("size"), Uri.parse(record.getString("folder")), GameKind.valueOf(record.getString("kind")),
      record.getLong("modified"))
    Entry(game, record.getLong("id"), record.getLong("version"), record.getInt("regions"))
  }.getOrNull()

  companion object {
    const val ACTION = "com.rfandango.haku_x.action.PINNED_GAME"

    fun cover(context: Context, game: Game, disc: DiscInfo?): Bitmap? {
      val source = LibraryPresentation(context).coverFile(game, disc).takeIf { it.isFile } ?: disc?.icon ?: return null
      val bitmap = BitmapFactory.decodeFile(source.path) ?: return null
      val scale = 144f / maxOf(bitmap.width, bitmap.height)
      if (scale >= 1f) return bitmap
      return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
        (bitmap.height * scale).toInt().coerceAtLeast(1), true).also { if (it != bitmap) bitmap.recycle() }
    }
  }
}
