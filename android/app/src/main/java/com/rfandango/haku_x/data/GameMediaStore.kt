package com.rfandango.haku_x.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore

/** SQLite serializes writes from the game process and reads from the library. */
internal class GameMediaStore(context: Context) : SQLiteOpenHelper(
  context.applicationContext, "game-media.db", null, 1,
) {
  private val resolver = context.contentResolver
  private val privateAuthority = context.packageName + ".game-media"

  data class Item(val uri: Uri, val mime: String, val created: Long)

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL("CREATE TABLE media (uri TEXT PRIMARY KEY, game TEXT NOT NULL, mime TEXT NOT NULL, created INTEGER NOT NULL)")
    db.execSQL("CREATE INDEX media_game_created ON media(game, created)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

  fun add(game: String, uri: Uri, mime: String) {
    writableDatabase.insertOrThrow("media", null, ContentValues().apply {
      put("uri", uri.toString())
      put("game", game)
      put("mime", mime)
      put("created", System.currentTimeMillis())
    })
  }

  fun items(game: String): List<Item> = readableDatabase.query(
    "media", arrayOf("uri", "mime", "created"), "game = ?", arrayOf(game),
    null, null, "created DESC",
  ).use { rows ->
    buildList {
      while (rows.moveToNext()) {
        val uri = Uri.parse(rows.getString(0))
        if (isAvailable(uri)) add(Item(uri, rows.getString(1), rows.getLong(2)))
      }
    }
  }

  fun delete(game: String, uri: Uri) {
    require(uri.authority == privateAuthority || isMediaStoreItem(uri))
    val count = resolver.delete(uri, null, null)
    check(count > 0 || !isAvailable(uri)) { "Capture could not be deleted" }
    writableDatabase.delete("media", "game = ? AND uri = ?", arrayOf(game, uri.toString()))
  }

  private fun isAvailable(uri: Uri): Boolean = runCatching {
    if (Build.VERSION.SDK_INT >= 30 && uri.authority == MediaStore.AUTHORITY) {
      val options = Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
      }
      val present = resolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), options, null)
        ?.use { it.moveToFirst() && it.getInt(0) == 0 } == true
      if (!present) return@runCatching false
    }
    resolver.openFileDescriptor(uri, "r")?.use { true } == true
  }.getOrDefault(false)

  companion object {
    fun isMediaStoreItem(uri: Uri): Boolean = uri.authority == MediaStore.AUTHORITY &&
      uri.lastPathSegment?.toLongOrNull() != null
  }
}
