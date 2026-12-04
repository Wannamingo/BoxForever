package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.rfandango.haku_x.R
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Locale

/** Images and Xbox folders share the same launch/relaunch/savestate entry. No game data is copied. */
object GameSources {
  val imageExtensions = setOf("iso", "xiso", "cso", "cci", "chd")
  data class Progress(val done: Long = 0)
  data class Choice(val label: String, val key: String)
  sealed interface Result {
    data class Ready(val uri: Uri, val networkDisc: String? = null) : Result
    data class Choose(val choices: List<Choice>) : Result
  }

  private fun redirect(context: Context, uri: Uri) = File(context.filesDir, "game_sources/${FolderDisc.key(uri)}.source.json")
  fun resolve(context: Context, uri: Uri): Uri = runCatching {
    val json = JSONObject(redirect(context, uri).readText())
    require(json.getString("source") == uri.toString())
    val target = Uri.parse(json.getString("target"))
    if (target.scheme == "file" && !File(target.path.orEmpty()).exists()) uri else target
  }.getOrDefault(uri)

  fun prepare(context: Context, original: Uri, selection: String? = null,
              progress: (Progress) -> Unit, cancelled: () -> Boolean): Result {
    fun check() { if (cancelled()) throw InterruptedIOException("Game preparation cancelled") }
    check()
    if (NetworkFolders.isNetwork(original)) {
      val verified = NetworkDisc.verify(context, original)
      check()
      return Result.Ready(original, verified.encode())
    }
    var doc = GameDocuments.stat(context, original)
    if (!doc.directory && doc.name.equals("default.xbe", true)) {
      val parent = if (original.scheme == "file") Uri.fromFile(File(original.path!!).parentFile!!) else {
        val id = DocumentsContract.getDocumentId(original)
        val parentId = id.substringBeforeLast('/', id.substringBefore(':') + ":")
        runCatching { DocumentsContract.buildDocumentUriUsingTree(original, parentId) }.getOrElse {
          throw IOException(context.getString(R.string.game_source_pick_folder))
        }
      }
      doc = GameDocuments.stat(context, parent)
    }
    if (!doc.directory) {
      val ext = doc.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
      if (ext !in imageExtensions) throw IOException(context.getString(R.string.game_source_pick_image))
      validateImage(context, doc)
      return Result.Ready(original)
    }
    progress(Progress())
    val candidates = ArrayList<GameDocuments.Doc>()
    val labels = HashMap<String, String>()
    var visited = 0
    val seen = HashSet<String>()
    fun find(dir: GameDocuments.Doc, path: String, depth: Int) {
      check()
      require(depth <= 64 && visited++ < 100_000 && seen.add(dir.uri.toString())) {
        context.getString(R.string.game_source_invalid_tree)
      }
      val children = GameDocuments.children(context, dir.uri)
      if (children.any { !it.directory && it.name.equals("default.xbe", true) }) {
        candidates += dir; labels[dir.uri.toString()] = path.ifEmpty { dir.name }; return
      }
      val fileNames = children.filterNot { it.directory }.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
      for (child in children) {
        val name = if (path.isEmpty()) child.name else "$path/${child.name}"
        if (child.directory) find(child, name, depth + 1)
        else if (!CciDisc.isContinuation(child.name) && CsoDisc.firstPartForContinuation(child.name) !in fileNames &&
          child.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in imageExtensions) {
          candidates += child; labels[child.uri.toString()] = name
        }
      }
    }
    find(doc, "", 0)
    if (candidates.isEmpty()) throw IOException(context.getString(R.string.game_source_not_found))
    val chosen = candidates.firstOrNull { it.uri.toString() == selection } ?: candidates.singleOrNull()
    if (chosen == null) return Result.Choose(candidates.map { Choice(labels.getValue(it.uri.toString()), it.uri.toString()) }.sortedBy { it.label })
    if (chosen.directory) FolderDisc.prepare(context, chosen.uri, cancelled) { progress(Progress(it.toLong())) }
    if (!chosen.directory) validateImage(context, chosen)
    check()
    FolderDisc.write(redirect(context, original), JSONObject().put("source", original.toString()).put("target", chosen.uri.toString()))
    return Result.Ready(original)
  }

  /** Library metadata reads the folder's XBE directly. */
  fun metadata(context: Context, uri: Uri): Pair<Uri, Boolean>? {
    if (NetworkFolders.isNetwork(uri)) return uri to false
    val target = resolve(context, uri)
    val doc = GameDocuments.stat(context, target)
    if (doc.directory) return GameDocuments.children(context, target)
      .firstOrNull { !it.directory && it.name.equals("default.xbe", true) }?.let { it.uri to true }
    if (doc.name.equals("default.xbe", true)) return target to true
    return if (doc.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in imageExtensions) target to false else null
  }

  fun open(context: Context, uri: Uri): ParcelFileDescriptor {
    if (NetworkFolders.isNetwork(uri)) return NetworkDisc.open(context, uri)
    val target = resolve(context, uri)
    val doc = GameDocuments.stat(context, target)
    return if (doc.directory) FolderDisc.open(context, target) else openImage(context, doc)
  }

  internal fun openImage(context: Context, doc: GameDocuments.Doc): ParcelFileDescriptor = when {
    CciDisc.isCci(doc) -> CciDisc.open(context, doc)
    doc.name.endsWith(".chd", true) -> ChdDisc.open(context, doc)
    CsoDisc.isCso(doc.name) -> CsoDisc.open(context, doc)
    else -> openRaw(context, doc.uri)
  }

  internal fun openRaw(context: Context, uri: Uri): ParcelFileDescriptor =
    context.contentResolver.openFileDescriptor(uri, "r")
      ?: throw IOException(context.getString(R.string.game_source_cannot_open))

  private fun validateImage(context: Context, doc: GameDocuments.Doc) {
    val chd = doc.name.endsWith(".chd", true)
    val cso = CsoDisc.isCso(doc.name)
    if (!chd && !cso && !CciDisc.isCci(doc)) return
    openImage(context, doc).use { descriptor ->
      ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use {
        val error = when {
          cso -> R.string.cso_invalid_image
          chd -> R.string.chd_invalid_image
          else -> R.string.cci_bad_part
        }
        val partition = try { XboxDisc.partitionOf(it.channel) } catch (cause: IOException) {
          if (!cso) throw cause
          throw IOException(context.getString(error, doc.name), cause)
        }
        if (partition == null) throw IOException(context.getString(error, doc.name))
      }
    }
  }
}
