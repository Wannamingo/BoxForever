package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.rfandango.haku_x.BundledDriverArchive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipInputStream

internal data class XboxTrainer(
  val name: String,
  val credits: String,
  val filename: String,
  val sha: String,
  val labels: List<String>,
  val entry: String? = null,
  val imported: File? = null,
) {
  val id get() = entry ?: "user:$sha.$extension"
  val extension get() = filename.substringAfterLast('.').lowercase(Locale.ROOT)
}

/** Embedded catalog plus user-supplied trainer files, for the running title only. */
internal class XboxTrainers(
  private val context: Context,
  private val inspect: (String) -> Array<String>?,
) {
  data class Release(val titleId: Long, val version: Long, val regions: Int) {
    val title get() = "%08X".format(Locale.ROOT, titleId)
    val key get() = "$title.${version.toString(16)}.${regions and 7}"
  }

  private val index by lazy {
    context.assets.open("$ASSETS/index.json").bufferedReader().use { JSONObject(it.readText()) }
  }
  private val prefs get() = context.getSharedPreferences("xbox_trainers", Context.MODE_PRIVATE)
  private fun imports(release: Release) = File(context.filesDir, "xbox_trainers/${release.title}")

  fun list(release: Release): List<XboxTrainer> {
    val rows = index.optJSONArray(release.title) ?: JSONArray()
    val bundled = (0 until rows.length()).map { i ->
      val row = rows.getJSONArray(i)
      val entry = row.getString(0)
      XboxTrainer(row.getString(2), row.getString(3), entry.substringAfterLast('/'), row.getString(1),
        (4 until row.length()).map(row::getString), entry = entry)
    }
    val added = imports(release).listFiles().orEmpty().sortedBy { it.name }.mapNotNull { file ->
      if (file.nameWithoutExtension.length != 64 || file.extension !in EXTENSIONS) null
      else importedInfo(release, file, readName(file))
    }
    return (bundled + added).filter {
      TrainerCompatibility.matches(release, it.filename, it.name)
    }
  }

  fun selection(release: Release, trainer: XboxTrainer): String {
    val option = prefs.getString(release.key, "").orEmpty()
    val bits = option.substringAfterLast('|', "")
    return bits.takeIf {
      option.substringBeforeLast('|') == trainer.id && bits.length == trainer.labels.size &&
        bits.all { c -> c == '0' || c == '1' }
    } ?: "0".repeat(trainer.labels.size)
  }

  fun save(release: Release, trainer: XboxTrainer, on: BooleanArray): Boolean {
    require(on.size == trainer.labels.size)
    val next = prefs.edit()
    if (on.any { it }) next.putString(release.key, trainer.id + "|" + on.joinToString("") { if (it) "1" else "0" })
    else next.remove(release.key)
    return next.commit()
  }

  fun argument(release: Release, trainers: List<XboxTrainer>): String? {
    for (trainer in trainers) {
      val options = selection(release, trainer)
      if ('1' !in options) continue
      val file = trainer.imported ?: cache(trainer)
      require(BundledDriverArchive.sha256(file) == trainer.sha)
      return "xtrainer=$options|${file.absolutePath}"
    }
    return null
  }

  @Synchronized fun importFile(release: Release, source: Uri) {
    val name = context.contentResolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
      ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: error("Trainer filename unavailable")
    val ext = name.substringAfterLast('.').lowercase(Locale.ROOT)
    require(ext in EXTENSIONS)
    val folder = imports(release).apply { mkdirs() }
    val temp = File.createTempFile(".incoming-", ".$ext", folder)
    try {
      context.contentResolver.openInputStream(source)?.use { copyBounded(it, temp) } ?: error("Trainer unavailable")
      val trainer = importedInfo(release, temp, name) ?: error("Trainer title mismatch or invalid trainer")
      require(TrainerCompatibility.matches(release, name, trainer.name))
      val file = File(folder, "${BundledDriverArchive.sha256(temp)}.$ext")
      Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      File(file.path + ".name").writeText(name.take(256))
    } finally {
      temp.delete()
    }
  }

  @Synchronized fun deleteImported(release: Release, trainer: XboxTrainer) {
    val file = requireNotNull(trainer.imported)
    require(file.canonicalFile == File(imports(release), "${trainer.sha}.${trainer.extension}").canonicalFile &&
      file.parentFile?.canonicalFile == imports(release).canonicalFile && trainer.extension in EXTENSIONS &&
      trainer.sha.matches(SHA256))

    val settings = prefs
    val updates = settings.edit()
    for ((key, value) in settings.all) {
      if (key.startsWith("${release.title}.") && (value as? String)?.substringBeforeLast('|') == trainer.id) {
        updates.remove(key)
      }
    }
    check(updates.commit())
    Files.deleteIfExists(file.toPath())
    File(file.path + ".name").delete()
  }

  private fun readName(file: File): String =
    runCatching { File(file.path + ".name").readText() }.getOrDefault(file.name)

  private fun importedInfo(release: Release, file: File, display: String): XboxTrainer? {
    val data = inspect(file.absolutePath) ?: return null
    if (data.size < 4 || data[2].split(',').none { it.equals(release.title, ignoreCase = true) }) return null
    return XboxTrainer(data[0], data[1], display, file.nameWithoutExtension, data.drop(3), imported = file)
  }

  private fun cache(trainer: XboxTrainer): File {
    val entry = checkNotNull(trainer.entry)
    val folder = File(context.cacheDir, "xbox_trainers").apply { mkdirs() }
    val dest = File(folder, "${trainer.sha}.${trainer.extension}")
    if (dest.isFile && BundledDriverArchive.sha256(dest) == trainer.sha) return dest
    val temp = File.createTempFile(".catalog-", ".tmp", folder)
    try {
      context.assets.open("$ASSETS/catalog.zip").use { raw ->
        ZipInputStream(raw.buffered()).use { zip ->
          while (true) {
            val candidate = zip.nextEntry ?: error("Trainer missing from catalog")
            if (candidate.name == entry) {
              copyBounded(zip, temp)
              break
            }
          }
        }
      }
      require(BundledDriverArchive.sha256(temp) == trainer.sha)
      Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      return dest
    } finally {
      temp.delete()
    }
  }

  private fun copyBounded(source: InputStream, dest: File) {
    dest.outputStream().use { out ->
      val buffer = ByteArray(8192)
      var size = 0
      while (true) {
        val count = source.read(buffer)
        if (count < 0) break
        size += count
        require(size <= MAX_BYTES)
        out.write(buffer, 0, count)
      }
    }
  }

  private companion object {
    const val ASSETS = "xbox-trainers"
    const val MAX_BYTES = 1 shl 20
    val EXTENSIONS = setOf("etm", "xbtf")
    val SHA256 = Regex("[a-f0-9]{64}")
  }
}

internal object TrainerCompatibility {
  private val global = Regex("\\b(?:global|region.free|worldwide|all regions)\\b", RegexOption.IGNORE_CASE)
  private val japan = Regex("\\b(?:ntsc[ -]?j|japan|jpn)\\b", RegexOption.IGNORE_CASE)
  private val america = Regex("\\b(?:ntsc[ -]?[mu]|usa)\\b", RegexOption.IGNORE_CASE)
  private val ntsc = Regex("\\bntsc\\b", RegexOption.IGNORE_CASE)
  private val pal = Regex("\\b(?:pal|europe|eur)\\b", RegexOption.IGNORE_CASE)
  private val revision = Regex("\\bxbe (?:version|rev(?:ision)?)\\s*[:=]?\\s*(0x[0-9a-f]+|[0-9]+)\\b", RegexOption.IGNORE_CASE)

  fun matches(release: XboxTrainers.Release, filename: String, title: String): Boolean {
    val text = "$filename $title"
    val version = revision.find(text)?.groupValues?.get(1)?.let {
      if (it.startsWith("0x", ignoreCase = true)) it.drop(2).toLongOrNull(16) else it.toLongOrNull()
    }
    if (version != null && release.version != version) return false
    if (global.containsMatchIn(text)) return true
    var area = 0
    if (japan.containsMatchIn(text)) area = area or DiscInfo.REGION_JAPAN
    if (america.containsMatchIn(text)) area = area or DiscInfo.REGION_NA
    if (ntsc.containsMatchIn(america.replace(japan.replace(text, ""), ""))) {
      area = area or DiscInfo.REGION_NA or DiscInfo.REGION_JAPAN
    }
    if (pal.containsMatchIn(text)) area = area or DiscInfo.REGION_REST_OF_WORLD
    val disc = release.regions and 7
    return disc == 0 || area == 0 || area and disc != 0
  }
}
