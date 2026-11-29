package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Last discovered cards. A refresh confirms whether each source is still available. */
internal class LibraryCatalog(context: Context) {
  private val file = AtomicFile(File(context.filesDir, "library-catalog.json"))

  fun read(folders: Set<Uri>): List<Game> = runCatching {
    val cards = JSONArray(file.readFully().toString(Charsets.UTF_8))
    buildList {
      for (i in 0 until cards.length()) {
        val card = cards.getJSONObject(i)
        val folder = Uri.parse(card.getString("folder"))
        if (folder in folders) add(Game(card.getString("title"), Uri.parse(card.getString("uri")),
          card.getString("path"), card.getLong("size"), folder,
          GameKind.valueOf(card.getString("kind")), card.getLong("modified")))
      }
    }
  }.getOrDefault(emptyList())

  fun write(games: List<Game>) {
    val cards = JSONArray()
    for (game in games) cards.put(JSONObject().put("title", game.title).put("uri", game.uri.toString())
      .put("path", game.relativePath).put("size", game.sizeBytes).put("folder", game.folder.toString())
      .put("kind", game.kind.name).put("modified", game.modified))
    val output = file.startWrite()
    try {
      output.write(cards.toString().toByteArray(Charsets.UTF_8))
      file.finishWrite(output)
    } catch (error: Exception) {
      file.failWrite(output)
      throw error
    }
  }
}
