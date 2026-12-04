package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.util.ArrayDeque
import java.util.Locale

/**
 * A game image; title is the file's name until its disc's own title is read
 * (DiscInfoCache). relativePath is within folder, the games folder it was
 * found in.
 */
data class Game(
  val title: String,
  val uri: Uri,
  val relativePath: String,
  val sizeBytes: Long,
  val folder: Uri,
  val kind: GameKind = GameKind.IMAGE,
  val modified: Long = 0,
)

enum class GameKind { IMAGE, FOLDER }

/** The games in a folder (and its subfolders): a listing, no image is opened. */
object GameScanner {
  private val gameExts = GameSources.imageExtensions

  /**
   * Every folder's games, by title. A file two folders reach (one inside the
   * other) is listed once: its document is the same, its URIs (one per
   * folder) are not. Blocking.
   */
  fun scan(context: Context, folders: List<Uri>): List<Game> = scanCatalog(context, folders).games

  data class Catalog(val games: List<Game>, val incompleteFolders: Set<Uri>)

  fun scanCatalog(context: Context, folders: List<Uri>, checkActive: () -> Unit = {},
    onGames: (List<Game>) -> Unit = {}): Catalog {
    val seen = HashSet<Pair<String?, String>>()
    val games = ArrayList<Game>()
    val incomplete = HashSet<Uri>()
    for (folder in folders) {
      checkActive()
      val reportBatch: (List<Game>) -> Unit = { candidates ->
        val batch = candidates.filter { seen.add(it.uri.authority to documentId(it.uri)) }
        if (batch.isNotEmpty()) {
          games.addAll(batch)
          onGames(batch)
        }
      }
      val complete = if (NetworkFolders.isNetwork(folder)) NetworkDisc.scan(context, folder, checkActive, reportBatch)
        else scanFolder(context, folder, checkActive, reportBatch)
      if (!complete) incomplete.add(folder)
    }
    return Catalog(games.sortedBy { it.title.lowercase(Locale.ROOT) }, incomplete)
  }

  private fun documentId(uri: Uri): String =
    if (NetworkFolders.isNetwork(uri)) uri.toString() else try {
      DocumentsContract.getDocumentId(uri)
    } catch (_: IllegalArgumentException) {
      uri.toString()
    }

  private val CHILD_COLUMNS = arrayOf(
    Document.COLUMN_DOCUMENT_ID,
    Document.COLUMN_DISPLAY_NAME,
    Document.COLUMN_MIME_TYPE,
    Document.COLUMN_SIZE,
    Document.COLUMN_LAST_MODIFIED,
  )

  /**
   * Blocking (SAF listing): call off the main thread. One query a folder for
   * its children's IDs, names, types and sizes (DocumentFile asked the
   * provider again for each child's name, type, type and size: 38 games
   * took the Odin 270 ms). The URIs are DocumentFile's.
   */
  fun scan(context: Context, folder: Uri): List<Game> = scan(context, listOf(folder))

  private fun scanFolder(context: Context, folder: Uri, checkActive: () -> Unit,
    onGames: (List<Game>) -> Unit): Boolean {
    val rootId = try {
      if (DocumentsContract.isDocumentUri(context, folder)) {
        DocumentsContract.getDocumentId(folder)
      } else {
        DocumentsContract.getTreeDocumentId(folder)
      }
    } catch (_: IllegalArgumentException) {
      return false
    }
    val stack = ArrayDeque<Pair<String, String>>()
    stack.add(rootId to "")

    var complete = true
    val visited = HashSet<String>()
    while (stack.isNotEmpty()) {
      checkActive()
      val (id, prefix) = stack.removeLast()
      if (!visited.add(id)) continue
      val batch = ArrayList<Game>()
      try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, id)
        data class Child(val id: String, val name: String, val mime: String?, val size: Long, val modified: Long)
        val entries = ArrayList<Child>()
        val cursor = context.contentResolver.query(children, CHILD_COLUMNS, null, null, null)
        if (cursor == null) {
          complete = false
          continue
        }
        cursor.use { c ->
          while (c.moveToNext()) {
            val childId = c.getString(0) ?: continue
            val name = c.getString(1) ?: continue
            val mime = c.getString(2)
            entries += Child(childId, name, mime, if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
          }
        }
        val executable = entries.firstOrNull { it.mime != Document.MIME_TYPE_DIR && it.name.equals("default.xbe", true) }
        if (executable != null) {
          val uri = DocumentsContract.buildDocumentUriUsingTree(folder, id)
          val name = prefix.trimEnd('/').substringAfterLast('/').ifEmpty { GameDocuments.stat(context, uri).name }
          batch += Game(toTitle(name, stripExtension = false), uri, prefix.trimEnd('/').ifEmpty { name }, executable.size, folder, GameKind.FOLDER, executable.modified)
        } else {
          val names = entries.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
          val images = entries.filter { !it.mime.isNullOrEmpty() && it.mime != Document.MIME_TYPE_DIR }
            .mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
          for (entry in entries) {
            val (childId, name, mime, size, modified) = entry
            if (mime == Document.MIME_TYPE_DIR) {
              // Converted dumps wait in their own folder, out of the library.
              if (!name.equals(XisoConverter.ORIGINALS_FOLDER, ignoreCase = true)) {
                stack.add(childId to "$prefix$name/")
              }
              continue
            }
            if (mime.isNullOrEmpty() || !isSupported(name) || CsoDisc.firstPartForContinuation(name) in images ||
              (CciDisc.isContinuation(name) && name.substringBeforeLast('.').substringBeforeLast('.').lowercase(Locale.ROOT) + ".1.cci" in names)) {
              continue
            }
            val lower = name.lowercase(Locale.ROOT)
            if (lower.endsWith(".iso") && !lower.endsWith(".xiso.iso") &&
              lower.removeSuffix(".iso") + ".xiso.iso" in images) continue
            batch += Game(
              title = toTitle(name),
              uri = DocumentsContract.buildDocumentUriUsingTree(folder, childId),
              relativePath = prefix + name,
              sizeBytes = size,
              folder = folder,
              modified = modified,
            )
          }
        }
      } catch (_: Exception) {
        complete = false
      }
      checkActive()
      if (batch.isNotEmpty()) onGames(batch)
    }
    return complete
  }

  private fun isSupported(name: String): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    if (lower.endsWith(".xiso.iso")) {
      return true
    }
    val ext = lower.substringAfterLast('.', "")
    return ext.isNotEmpty() && ext in gameExts
  }

  /** A game's title from its file's name (toTitle); brackets kept when asked. */
  fun fileTitle(relativePath: String, brackets: Boolean = false, folder: Boolean = false): String =
    toTitle(relativePath.substringAfterLast('/'), brackets, stripExtension = !folder)

  /**
   * A file's name as a title: the extension dropped, and anything in
   * brackets too ("(USA, Japan) (En,Ja)", "[!]"), unless that leaves nothing.
   */
  private fun toTitle(fileName: String, brackets: Boolean = false, stripExtension: Boolean = true): String {
    val lower = fileName.lowercase(Locale.ROOT)
    val name = when {
      stripExtension && lower.endsWith(".1.cci") -> fileName.dropLast(".1.cci".length)
      stripExtension && lower.endsWith(".1.cso") -> fileName.dropLast(".1.cso".length)
      stripExtension && lower.endsWith(".xiso.iso") -> fileName.dropLast(".xiso.iso".length)
      stripExtension && fileName.contains('.') -> fileName.substringBeforeLast('.')
      else -> fileName
    }.trim()
    if (brackets) return name
    return name.replace(BRACKETED, " ").replace(SPACES, " ").trim().ifEmpty { name }
  }

  // Every bracket escaped: Android's ICU regex rejects a bare '}' (and ']').
  private val BRACKETED = Regex("""\([^\)]*\)|\[[^\]]*\]|\{[^\}]*\}""")
  private val SPACES = Regex("""\s+""")
}
