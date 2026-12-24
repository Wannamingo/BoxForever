package com.rfandango.haku_x.data

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * A mod (mods/README.md): its folder name, what it says about itself, its XBE
 * patches (file, line) and the vblank rate it asks for (0: the video mode's).
 */
data class ModInfo(
  val id: String,
  val name: String,
  val description: String,
  val author: String,
  val patches: List<Pair<String, String>>,
  val refresh: Int = 0,
  val sourceDigest: String? = null,
  /** The regions its "region:" line lists (ModRegions); 0: no such line, it fits every disc. */
  val regions: Int = 0,
)

/** A cheat (mods/README.md): its name, note, once, and its code lines as written. */
data class CheatInfo(val name: String, val note: String, val once: Boolean, val code: List<String>)

/** A disc's mods and cheats. */
class GameMods(val mods: List<ModInfo>, val cheats: List<CheatInfo>) {
  val isEmpty get() = mods.isEmpty() && cheats.isEmpty()
}

/**
 * The repository's mods/ folder, packed as the APK's assets/mods: a folder
 * per game key (GameOverrides.gameKey: title ID and certificate version,
 * 54430006.6, or a title ID alone), a cheats.txt and a folder per mod in it.
 */
object ModCatalog {
  private const val ROOT = "mods"
  private const val TAG = "hakuX-mods"
  /** A game key of a disc release: its title ID and its certificate version (54430006.6). */
  private val RELEASE_KEY = Regex("[0-9A-F]{8}\\.\\d+")
  /** Game key (upper case) -> its folder's name as the repository has it. */
  @Volatile private var folders: Map<String, String>? = null

  private fun folders(context: Context): Map<String, String> = folders ?: run {
    val map = context.assets.list(ROOT).orEmpty().associateBy { it.uppercase(Locale.ROOT) }
    folders = map
    map
  }

  /**
   * The packed folders of a game key, the title's first and then the release's: 54430006 holds the
   * title's mods that each say the regions they fit (their "region:" line), 54430006.6 what fits
   * that release only.
   */
  private fun gameFolders(context: Context, gameKey: String): List<String> {
    val key = gameKey.uppercase(Locale.ROOT)
    val all = folders(context)
    val title = if (RELEASE_KEY.matches(key)) all[key.substringBefore('.')] else null
    return listOfNotNull(title, all[key])
  }

  /** The packed folder that has this mod (the release's before the title's). */
  private fun folderOf(context: Context, gameKey: String, mod: String): String? =
    gameFolders(context, gameKey).lastOrNull { context.assets.list("$ROOT/$it").orEmpty().contains(mod) }

  /** Whether the disc with this game key has mods or cheats (the disc's regions aside: not known here). */
  fun has(context: Context, gameKey: String) = !load(context, gameKey, ModRegions.ANY).isEmpty

  fun userRoot(context: Context) = File(context.filesDir, "user_mods")

  /**
   * The disc's mods (the packed ones by folder name, then the user's) and cheats (in file order). A
   * mod that lists regions is the disc's only if the disc is made for one of them: discRegions are
   * the disc's (XboxDisc.regions, 0 when not known: only the mods that list none).
   */
  fun load(context: Context, gameKey: String, discRegions: Int): GameMods {
    val am = context.assets
    val dirs = gameFolders(context, gameKey)
    val builtIn = dirs.flatMap { dir ->
      am.list("$ROOT/$dir").orEmpty().sorted().mapNotNull { id ->
        text(am, "$ROOT/$dir/$id/mod.txt")?.let { parseMod(id, it) }
      }
    }.associateBy { it.id }.values.sortedBy { it.id }
    val mods = (builtIn + UserModPack.mods(userRoot(context), gameKey)).filter { ModRegions.fits(it.regions, discRegions) }
    val builtInCheats = dirs.flatMap { dir -> text(am, "$ROOT/$dir/cheats.txt")?.let { parseCheats(it) }.orEmpty() }
    val cheats = (builtInCheats + UserModPack.cheats(userRoot(context), gameKey)).associateBy { it.name }.values.toList()
    return GameMods(mods, cheats)
  }

  private fun text(am: AssetManager, path: String): String? =
    runCatching { am.open(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()

  private fun content(line: String) = line.trim().takeUnless { it.isEmpty() || it.startsWith("#") }

  private fun header(line: String): Pair<String, String>? {
    val colon = line.indexOf(':')
    if (colon <= 0) return null
    val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
    return if (key.all { it.isLetter() }) key to line.substring(colon + 1).trim() else null
  }

  internal fun parseMod(id: String, text: String): ModInfo {
    val fields = mutableMapOf<String, String>()
    val patches = mutableListOf<Pair<String, String>>()
    var xbe: String? = null
    for (raw in text.lines()) {
      val line = content(raw) ?: continue
      if (line.startsWith("[") && line.endsWith("]")) {
        xbe = line.substring(1, line.length - 1).trim()
        continue
      }
      val x = xbe
      if (x != null) {
        patches += x to line
      } else {
        header(line)?.let { (k, v) -> fields[k] = v }
      }
    }
    return ModInfo(
      id = id,
      name = fields["name"]?.takeIf { it.isNotEmpty() } ?: id,
      description = fields["description"].orEmpty(),
      author = fields["author"].orEmpty(),
      patches = patches,
      refresh = fields["refresh"]?.toIntOrNull() ?: 0,
      sourceDigest = fields["sourcedigest"],
      regions = fields["region"]?.let { ModRegions.parse(it) } ?: 0,
    )
  }

  internal fun parseCheats(text: String): List<CheatInfo> {
    val out = mutableListOf<CheatInfo>()
    var name: String? = null
    var note = ""
    var once = false
    val code = mutableListOf<String>()
    fun flush() {
      name?.let { out += CheatInfo(it, note, once, code.toList()) }
      note = ""
      once = false
      code.clear()
    }
    for (raw in text.lines()) {
      val line = content(raw) ?: continue
      if (line.startsWith("[") && line.endsWith("]")) {
        flush()
        name = line.substring(1, line.length - 1).trim()
        continue
      }
      if (name == null) continue
      val h = header(line)
      when {
        h?.first == "note" -> note = h.second
        line.equals("once", ignoreCase = true) -> once = true
        else -> code += line
      }
    }
    flush()
    return out
  }

  /** A package's disc paths, without extracting APK assets for the UI. */
  fun paths(context: Context, gameKey: String, mod: String): List<String> {
    if (mod.startsWith(UserModPack.PREFIX)) return UserModPack.files(userRoot(context), gameKey, mod).map { it.first }
    val dir = folderOf(context, gameKey, mod) ?: return emptyList()
    return assetPaths(context.assets, "$ROOT/$dir/$mod/files")
  }

  private fun assetPaths(am: AssetManager, root: String): List<String> = buildList {
    fun visit(rel: String) {
      val children = am.list("$root/$rel").orEmpty()
      if (children.isEmpty()) add(rel)
      else children.forEach { visit("$rel/$it") }
    }
    am.list(root).orEmpty().forEach(::visit)
  }

  /**
   * A mod's files (assets mods/<game>/<mod>/files/...) in the app's storage
   * for the core to read, extracted again after the app changed: their disc
   * paths and host files.
   */
  fun extract(context: Context, gameKey: String, mod: String): List<Pair<String, File>> {
    if (mod.startsWith(UserModPack.PREFIX)) return UserModPack.files(userRoot(context), gameKey, mod)
    val dir = folderOf(context, gameKey, mod) ?: return emptyList()
    val am = context.assets
    val src = "$ROOT/$dir/$mod/files"
    val dst = File(context.filesDir, "mods/${gameKey.uppercase(Locale.ROOT)}/$mod")
    val files = File(dst, "files")
    val stamp = File(dst, ".stamp")
    val app = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
    if (stamp.isFile && stamp.readText() == app) {
      return files.walkTopDown().filter { it.isFile }.map { it.relativeTo(files).path to it }.toList()
    }
    dst.deleteRecursively()
    val out = assetPaths(am, src).mapNotNull { rel ->
      val asset = "$src/$rel"
      val target = File(files, rel)
      target.parentFile?.mkdirs()
      runCatching { am.open(asset).use { i -> target.outputStream().use { i.copyTo(it) } } }
        .onFailure { Log.w(TAG, "$asset: ${it.message}"); target.delete() }
        .getOrNull()?.let { rel to target }
    }
    dst.mkdirs()
    stamp.writeText(app)
    return out
  }
}

/**
 * One disc's choices. Mod and cheat flags keep their Boolean entries. A file
 * preference maps its normalized path to the enabled package to use. Both
 * processes read the latest file, and writers lock the whole read/modify/write.
 */
class ModChoices(context: Context, private val game: String) {
  private val file = File(context.filesDir, FILE)
  private val app = context.applicationContext

  fun mod(id: String) = read().optBoolean("$game/mod/$id", false)
  fun setMod(id: String, on: Boolean) = write("$game/mod/$id" to true.takeIf { on })
  fun cheat(name: String) = read().optBoolean("$game/cheat/$name", false)
  fun setCheat(name: String, on: Boolean) = write("$game/cheat/$name" to true.takeIf { on })
  fun setFile(path: String, id: String?) = write("$game/file/$path" to id)
  fun enableFile(path: String, id: String) = write("$game/mod/$id" to true, "$game/file/$path" to id)

  internal class Snapshot(private val game: String, private val data: JSONObject) {
    fun mod(id: String) = data.optBoolean("$game/mod/$id", false)
    fun cheat(name: String) = data.optBoolean("$game/cheat/$name", false)
    val files: Map<String, String> = buildMap {
      val prefix = "$game/file/"
      data.keys().forEach { key ->
        if (key.startsWith(prefix)) (data.opt(key) as? String)?.let { put(key.removePrefix(prefix), it) }
      }
    }
  }

  internal fun snapshot() = Snapshot(game, read())

  private fun read(): JSONObject = synchronized(LOCK) {
    if (!file.exists()) {
      // the choices the shared preferences (per_game_mods) held before; the file is left as it was
      val old = app.getSharedPreferences(NAME, Context.MODE_PRIVATE).all
      return JSONObject().apply { for ((k, v) in old) if (v is Boolean) put(k, v) }
    }
    try {
      JSONObject(file.readText())
    } catch (_: Exception) {
      JSONObject()
    }
  }

  private fun write(vararg entries: Pair<String, Any?>) {
    synchronized(LOCK) {
      RandomAccessFile(File(file.parentFile, "$FILE.lock"), "rw").use { lockFile ->
        lockFile.channel.lock().use {
          val o = read()
          for ((key, value) in entries) {
            if (value == null) o.remove(key) else o.put(key, value)
          }
          val tmp = File(file.parentFile, "$FILE.${android.os.Process.myPid()}.tmp")
          try {
            tmp.writeText(o.toString())
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
          } finally {
            tmp.delete()
          }
        }
      }
    }
  }

  companion object {
    const val NAME = "per_game_mods"
    private const val FILE = "mod_choices.json"
    private val LOCK = Any()
    private val GAME_KEY = Regex("[0-9A-Fa-f]{8}\\.[0-9]+")

    internal fun validFileEntry(key: String, value: Any): Boolean {
      val rest = key.substringAfter('/', "")
      if (!rest.startsWith("file/") || !GAME_KEY.matches(key.substringBefore('/'))) return false
      val path = rest.removePrefix("file/")
      return value is String && value.isNotBlank() && value.length <= 512 &&
        value.none { it.isISOControl() || it == '/' || it == '\\' } &&
        path.none { it.isISOControl() } && path.split('/').none { it == "." || it == ".." } && ModFiles.key(path) == path
    }
  }
}

/**
 * The run's manifest for the core (native/core/mods.h): the enabled mods'
 * files and XBE patches, every cheat with its state. The cheats in their
 * order here are the in-game menu's (nativeSetCheat takes the index).
 */
object ModRun {
  private const val TAG = "hakuX-mods"

  /**
   * What the "offset" and "search" lines of the mods come to on this disc, by (XBE, line): each
   * becomes "0xADDRESS: old -> new" lines that the core takes, from default.xbe as the disc has it, or
   * is rejected: an offset whose file doesn't hold the bytes it expects, a search that is in no place
   * or in more than one, a line that is not well made, a section other than default.xbe, an XBE that
   * can't be read. Other lines aren't in the map.
   */
  private fun resolveXbePatches(context: Context, disc: Uri?, mods: List<ModInfo>): Map<Pair<String, String>, XbeResolution> {
    val out = HashMap<Pair<String, String>, XbeResolution>()
    val todo = LinkedHashMap<Pair<String, String>, Triple<String, String, XbePatch>>()
    for (mod in mods) {
      for ((xbe, line) in mod.patches) {
        val key = xbe to line
        if (key in out || key in todo) continue
        val patch = XbePatch.parse(line)
        val why = when {
          patch == null -> if (XbePatch.claims(line)) "not well made (mods/README.md)" else continue
          !xbe.equals("default.xbe", ignoreCase = true) -> "offset and search lines work in [default.xbe] only"
          else -> {
            todo[key] = Triple(mod.id, line, patch)
            continue
          }
        }
        Log.w(TAG, "${mod.id}: [$xbe] \"${line.take(60)}\": $why")
        out[key] = XbeResolution.Rejected(why)
      }
    }
    if (todo.isEmpty()) return out
    val image = disc?.let { XboxDisc.open(context, it) { d -> d.xbeImage() } }
    for ((key, v) in todo) {
      val (id, line, patch) = v
      val result = if (image == null) XbeResolution.Rejected("default.xbe can't be read from the disc") else patch.resolve(image)
      if (result is XbeResolution.Rejected) Log.w(TAG, "$id: \"${line.take(60)}\": ${result.why}")
      out[key] = result
    }
    return out
  }

  /**
   * The manifest written (null: the game has none), and the run's cheats. disc is the game's image:
   * its regions say which mods are the game's, and its default.xbe is where the "offset" and
   * "search" lines are checked and land. A mod with one that doesn't fit the disc is left out whole,
   * its file replacements too (a patch made for another build of the game, half done, could break it).
   */
  fun write(context: Context, gameKey: String, disc: Uri): Pair<File, List<CheatInfo>>? {
    val regions = XboxDisc.open(context, disc) { it.regions } ?: 0
    val game = ModCatalog.load(context, gameKey, regions)
    if (game.isEmpty) return null
    val choices = ModChoices(context, gameKey).snapshot()
    val lines = mutableListOf<String>()
    val resolved = resolveXbePatches(context, disc, game.mods)
    val fitting = modsThatFit(game.mods, resolved)
    for (mod in game.mods) if (mod !in fitting) Log.w(TAG, "${mod.id}: doesn't fit this disc, left out")
    val on = fitting.filter { choices.mod(it.id) }
    val digests = mutableMapOf<String, String?>()
    val files = on.flatMap { mod ->
      ModCatalog.extract(context, gameKey, mod.id).mapNotNull { (discPath, file) ->
        val expected = mod.sourceDigest
        if (expected != null) {
          if (discPath !in digests) {
            digests[discPath] = runCatching { GameDelta.sourceDigest(context, disc, discPath) }.getOrNull()
          }
          if (digests[discPath] != expected) {
            Log.w(TAG, "$gameKey: ignoring ${mod.id}, original file differs ($discPath)")
            return@mapNotNull null
          }
        }
        ModFile(mod, discPath, file)
      }
    }
    for (entry in ModFiles.apply(files, choices.files)) {
      lines += "file\t${entry.path.replace('/', '\\')}\t${entry.value.absolutePath}"
    }
    for (mod in fitting) {
      // a mod that is off too: a savestate saved with it on gets the disc's bytes back
      val kind = if (mod in on) "patch" else "patchoff"
      for ((xbe, line) in mod.patches) {
        val own = (resolved[xbe to line] as? XbeResolution.Lines)?.lines ?: listOf(line)
        for (p in own) lines += "$kind\t$xbe\t${mod.id}\t$p"
      }
    }
    on.maxOfOrNull { it.refresh }?.takeIf { it > 0 }?.let { lines += "refresh\t$it" }
    for (c in game.cheats) {
      lines += "cheat\t${if (!c.once && choices.cheat(c.name)) 1 else 0}\t${if (c.once) 1 else 0}\t${c.name}"
      for (l in c.code) lines += "code\t$l"
    }
    val file = File(context.filesDir, "native/mods.txt")
    file.parentFile?.mkdirs()
    file.writeText(lines.joinToString("\n", postfix = "\n"))
    Log.i(TAG, "$gameKey: ${on.size} of ${game.mods.size} mods on, ${game.cheats.size} cheats")
    return file to game.cheats
  }
}
