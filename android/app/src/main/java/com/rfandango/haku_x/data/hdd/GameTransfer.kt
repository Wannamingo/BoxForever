package com.rfandango.haku_x.data.hdd

import android.content.Context
import com.rfandango.haku_x.data.CalibrationStore
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.GameSetting
import com.rfandango.haku_x.data.GyroscopeMode
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.SettingsProfileStore
import com.rfandango.haku_x.data.SlotArchive
import com.rfandango.haku_x.data.XboxMemory
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.Locale
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Portable data for one edition, with staged validation before an import makes any changes. */
internal class GameTransfer(private val context: Context, private val disc: DiscInfo, private val title: String) {
  data class Parts(val udata: Boolean, val tdata: Boolean, val slots: Set<Int>, val profile: Boolean) {
    val any get() = udata || tdata || slots.isNotEmpty() || profile
  }
  data class Plan(val folder: File, val title: String, val parts: Parts, val occupied: Set<Int>,
    val protected: Set<Int>) : AutoCloseable {
    override fun close() { folder.deleteRecursively() }
  }

  private val id = disc.titleIdText
  private val key = GameOverrides.gameKey(disc.titleId, disc.version, null)
  private val states = SaveStateStore(context, key)
  private val stateDir get() = states.state(1).parentFile!!
  private val native = File(context.filesDir, "native")
  private val e = XboxHdd.folder(HddStore(context).root, 1)
  private val overrides = GameOverrides(context, key)
  private val experience = ExperienceStore(context)

  fun available(): Parts = Parts(titleData("UDATA").isDirectory, titleData("TDATA").isDirectory,
    states.saved().toSet(), true)

  fun write(output: OutputStream, pick: Parts) {
    require(pick.any && pick.slots.all { it in 0..SaveStateStore.QUICK_SLOT })
    requireIdle()
    SaveStateStore.locked(stateDir.parentFile!!) {
      require(pick.slots.all { states.state(it).isFile }) { "A selected slot is missing" }
      val supported = available()
      require(!pick.udata || supported.udata)
      require(!pick.tdata || supported.tdata)
      var total = 0L
      var count = 0
      ZipOutputStream(output.buffered()).use { zip ->
        zip.setLevel(Deflater.BEST_SPEED)
        val manifest = JSONObject().put("format", 1).put("title", title).put("id", id)
          .put("version", disc.version).put("regions", disc.regions).put("udata", pick.udata)
          .put("tdata", pick.tdata).put("profile", pick.profile).put("slots", JSONArray(pick.slots.sorted()))
        zip.putNextEntry(ZipEntry(MANIFEST))
        zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        fun include(name: String, file: File) {
          check(!Files.isSymbolicLink(file.toPath())) { "A source is a symbolic link" }
          total += if (file.isFile) file.length() else 0
          require(++count <= MAX_ENTRIES && total <= MAX_BYTES) { "Archive exceeds size limit" }
          zip.putNextEntry(ZipEntry(if (file.isDirectory) name + "/" else name).apply { time = file.lastModified() })
          if (file.isFile) file.inputStream().use { it.copyTo(zip) }
          zip.closeEntry()
        }
        for (area in listOf("UDATA", "TDATA")) {
          if (area == "UDATA" && !pick.udata || area == "TDATA" && !pick.tdata) continue
          val root = titleData(area)
          root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach {
            include(if (it == root) area else area + "/" + it.relativeTo(root).invariantSeparatorsPath, it)
          }
        }
        for (slot in pick.slots.sorted()) for (suffix in listOf("hxs", "jpg", "properties")) {
          val name = "slot" + slot + "." + suffix
          File(stateDir, name).takeIf(File::isFile)?.let { include("states/" + name, it) }
        }
        for (blob in requiredBlobs(stateDir, File(stateDir, "blobs"), pick.slots))
          include("blobs/" + blob.name, blob)
        if (pick.profile) {
          zip.putNextEntry(ZipEntry(PROFILE))
          zip.write(profile().toByteArray(Charsets.UTF_8))
          zip.closeEntry()
        }
      }
    }
  }

  fun inspect(input: InputStream): Plan {
    val folder = File(context.cacheDir, "game-transfer-" + UUID.randomUUID()).apply { mkdirs() }
    try {
      ZipInputStream(input.buffered()).use { zip ->
        val first = zip.nextEntry
        require(first?.name == MANIFEST && !first.isDirectory) { "Unknown game archive" }
        val metadata = JSONObject(readText(zip))
        require(metadata.getInt("format") == 1 && metadata.getString("id") == id &&
          metadata.getLong("version") == disc.version && metadata.getInt("regions") == disc.regions) {
          "The archive belongs to a different game edition"
        }
        val slots = metadata.getJSONArray("slots").let { a -> (0 until a.length()).mapTo(linkedSetOf()) { a.getInt(it) } }
        val parts = Parts(metadata.getBoolean("udata"), metadata.getBoolean("tdata"), slots, metadata.getBoolean("profile"))
        require(parts.any && slots.all { it in 0..SaveStateStore.QUICK_SLOT })
        val paths = HashSet<String>()
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
          val entry = zip.nextEntry ?: break
          val name = entry.name.trimEnd('/')
          val pieces = name.split('/')
          require(name.length in 1..1024 && pieces.all { it.isNotEmpty() && it !in listOf(".", "..") &&
            it.none { ch -> ch == '\\' || ch == ':' || ch.code < 32 } } &&
            paths.add(name.lowercase(Locale.ROOT)) && paths.size <= MAX_ENTRIES) { "Invalid archive entry" }
          require(when (pieces[0]) {
            "UDATA" -> parts.udata && (pieces.size > 1 || entry.isDirectory)
            "TDATA" -> parts.tdata && (pieces.size > 1 || entry.isDirectory)
            "states" -> pieces.size == 2 && !entry.isDirectory && STATE.matchEntire(pieces[1])
              ?.groupValues?.get(1)?.toIntOrNull() in slots
            "blobs" -> pieces.size == 2 && !entry.isDirectory && slots.isNotEmpty() && BLOB.matches(pieces[1])
            PROFILE -> pieces.size == 1 && !entry.isDirectory && parts.profile
            else -> false
          }) { "Unexpected archive entry" }
          val dest = File(folder, name)
          if (entry.isDirectory) dest.mkdirs() else {
            dest.parentFile!!.mkdirs()
            dest.outputStream().use { output ->
              while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_BYTES && (name != PROFILE || output.channel.position() + n <= TEXT_LIMIT)) {
                  "Archive exceeds size limit"
                }
                output.write(buffer, 0, n)
              }
            }
            if (entry.time >= 0) dest.setLastModified(entry.time)
          }
          zip.closeEntry()
        }
        require(!parts.udata || File(folder, "UDATA").isDirectory)
        require(!parts.tdata || File(folder, "TDATA").isDirectory)
        require(parts.slots.all { XboxMemory.savedRamMb(File(folder, "states/slot" + it + ".hxs")) != null }) {
          "Missing or invalid slot"
        }
        requiredBlobs(File(folder, "states"), File(folder, "blobs"), slots)
        if (parts.profile) decodeProfile(File(folder, PROFILE).readText())
        return Plan(folder, metadata.getString("title").take(120), parts, states.saved().toSet(),
          states.saved().filterTo(HashSet()) { states.metadata(it).isProtected })
      }
    } catch (error: Exception) {
      folder.deleteRecursively()
      throw error
    }
  }

  fun restore(plan: Plan, pick: Parts, allowReplacement: Set<Int>) {
    require(pick.any && (!pick.udata || plan.parts.udata) && (!pick.tdata || plan.parts.tdata) &&
      (!pick.profile || plan.parts.profile) && plan.parts.slots.containsAll(pick.slots))
    requireIdle()
    SaveStateStore.locked(stateDir.parentFile!!) {
      require(pick.slots.none { states.metadata(it).isProtected }) { "A selected slot is protected" }
      require(pick.slots.all { !states.state(it).exists() || it in allowReplacement }) { "A slot changed after the preview" }
      val before = if (pick.profile) decodeProfile(profile()) else null
      native.mkdirs()
      val stage = File(native, ".game-transfer-" + UUID.randomUUID()).apply { mkdirs() }
      val changed = mutableListOf<Pair<File, File?>>()
      var profileTouched = false
      var rollback = true
      try {
        val next = File(stage, "next").apply { mkdirs() }
        val swaps = ArrayList<Pair<File, File>>()
        for ((area, use) in listOf("UDATA" to pick.udata, "TDATA" to pick.tdata)) {
          if (!use) continue
          val dest = titleData(area)
          val future = File(next, area)
          if (dest.isDirectory) copyTree(dest, future)
          copyTree(File(plan.folder, area), future)
          swaps.add(dest to future)
        }
        if (pick.slots.isNotEmpty()) {
          val future = File(next, "states")
          if (stateDir.isDirectory) copyTree(stateDir, future)
          future.mkdirs()
          for (slot in pick.slots) for (ext in listOf("hxs", "jpg", "properties")) {
            val name = "slot" + slot + "." + ext
            val from = File(plan.folder, "states/" + name)
            val to = File(future, name)
            if (from.isFile) copyTree(from, to)
            else if (to.exists()) check(to.delete())
          }
          val cache = File(future, "blobs")
          for (blob in requiredBlobs(File(plan.folder, "states"), File(plan.folder, "blobs"), pick.slots)) {
            val target = File(cache, blob.name)
            val existing = cacheBlob(cache, blob.name.removeSuffix(".gz"))
            if (existing?.name == target.name) {
              require(target.isFile && target.length() == blob.length() &&
                SlotArchive.digest(target) == SlotArchive.digest(blob)) { "A cache file conflicts with the archive" }
            } else if (existing == null) {
              check(cache.isDirectory || cache.mkdirs())
              copyTree(blob, target)
            }
          }
          swaps.add(stateDir to future)
        }
        val after = if (pick.profile) decodeProfile(File(plan.folder, PROFILE).readText()) else null
        for ((index, swap) in swaps.withIndex()) {
          val (dest, future) = swap
          dest.parentFile!!.mkdirs()
          val backup = if (dest.exists()) File(stage, "old-" + index).also { move(dest, it) } else null
          changed.add(dest to backup)
          move(future, dest)
        }
        if (after != null) {
          profileTouched = true
          applyProfile(after)
        }
      } catch (error: Exception) {
        if (profileTouched && before != null && runCatching { applyProfile(before) }.isFailure) rollback = false
        for ((installed, original) in changed.asReversed()) {
          if (installed.exists() && !installed.deleteRecursively()) rollback = false
          if (original != null && runCatching { move(original, installed) }.isFailure) rollback = false
        }
        if (!rollback) throw IllegalStateException("Restore interrupted. Original files kept in " + stage.path, error)
        throw error
      } finally {
        if (rollback) stage.deleteRecursively()
      }
    }
  }

  private fun requireIdle() {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game first" }
  }

  private fun titleData(area: String): File {
    val parent = matching(e, area)
    return matching(parent, id)
  }

  private fun matching(dir: File, name: String): File =
    dir.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: File(dir, name)

  private fun requiredBlobs(directory: File, cache: File, slots: Set<Int>): List<File> {
    val hashes = slots.flatMapTo(sortedSetOf<String>()) { slot ->
      SlotArchive.references(File(directory, "slot$slot.hxs"), key)
    }
    return hashes.map { cacheBlob(cache, it) ?: error("A cache file required by the selected slots is missing") }
  }

  private fun cacheBlob(cache: File, hash: String): File? =
    listOf(File(cache, "$hash.gz"), File(cache, hash)).firstOrNull(File::isFile)

  private fun copyTree(from: File, to: File) {
    require(!Files.isSymbolicLink(from.toPath()) && !Files.isSymbolicLink(to.toPath()))
    if (from.isDirectory) {
      check(to.isDirectory || to.mkdirs())
      for (child in from.listFiles().orEmpty()) copyTree(child, matching(to, child.name))
      to.setLastModified(from.lastModified())
    } else {
      from.copyTo(to, overwrite = true)
      to.setLastModified(from.lastModified())
    }
  }

  private data class Profile(val core: Map<GameSetting, String>, val driver: String?,
    val gyroMode: GyroscopeMode, val gyroSensitivity: Int, val options: Map<ExperienceSetting, Int>)

  private fun profile(): String {
    val core = JSONObject()
    for (field in GameSetting.entries) overrides[field]?.let { core.put(field.key, it) }
    val options = JSONObject()
    for ((field, value) in experience.own(key)) options.put(field.key, value)
    return JSONObject().put("core", core).put("driver", overrides.gpuDriver ?: JSONObject.NULL)
      .put("gyroMode", overrides.gyroscopeMode.id).put("gyroSensitivity", overrides.gyroscopeSensitivity)
      .put("options", options).toString()
  }

  private fun decodeProfile(text: String): Profile {
    val json = JSONObject(text)
    val core = json.getJSONObject("core")
    val settings = core.keys().asSequence().associate { name ->
      val field = GameSetting.entries.first { it.key == name }
      val value = core.getString(name)
      require(SettingsProfileStore.valid(field, value))
      field to value
    }
    val driver = if (json.isNull("driver")) null else json.getString("driver").also {
      require(com.rfandango.haku_x.GpuDriverHelper.validGameDriverId(it))
    }
    val options = json.getJSONObject("options")
    val extras = options.keys().asSequence().associate { name ->
      val field = ExperienceSetting.entries.first { it.key == name }
      val value = options.getInt(name)
      require(field.accepts(value))
      field to value
    }
    val gyro = GyroscopeMode.entries.first { it.id == json.getString("gyroMode") }
    val sensitivity = json.getInt("gyroSensitivity")
    require(sensitivity in GameOverrides.GYROSCOPE_SENSITIVITIES)
    return Profile(settings, driver, gyro, sensitivity, extras)
  }

  private fun applyProfile(profile: Profile) {
    check(overrides.replaceSettings(profile.core, profile.driver, profile.gyroMode, profile.gyroSensitivity)) {
      "Could not store the game profile"
    }
    experience.setAll(ExperienceSetting.entries.associateWith { profile.options[it] }, key)
  }

  private fun move(from: File, to: File) { Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE) }

  private fun readText(input: InputStream): String {
    val bytes = ByteArrayOutputStream()
    val chunk = ByteArray(4096)
    while (true) {
      val n = input.read(chunk)
      if (n < 0) break
      require(bytes.size() + n <= TEXT_LIMIT)
      bytes.write(chunk, 0, n)
    }
    return bytes.toByteArray().toString(Charsets.UTF_8)
  }

  companion object {
    private const val MANIFEST = "boxforever-game.json"
    private const val PROFILE = "profile.json"
    private const val TEXT_LIMIT = 65536
    private const val MAX_ENTRIES = 40_000
    private const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    private val STATE = Regex("slot(\\d{1,2})\\.(hxs|jpg|properties)")
    private val BLOB = Regex("[0-9a-f]{32}(\\.gz)?")
  }
}
