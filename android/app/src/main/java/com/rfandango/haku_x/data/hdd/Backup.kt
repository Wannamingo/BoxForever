package com.rfandango.haku_x.data.hdd

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.Properties
import java.util.zip.CheckedInputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A hakuX backup: one zip of what the native core keeps of the console (files/native): its disk (hdd/:
 * every partition's folder, the raw partition heads, eeprom.bin) and, when asked, the savestates
 * (states/). The cache drives can be left out, as games fill them again. It's hakuX's own format, for
 * another hakuX or to keep: its saves stay as signed here, so neither making nor restoring one needs a
 * BIOS. Its first entry (MARKER) says what it holds; SaveArchive's zips carry one too.
 */
object Backup {
  const val MARKER = "hakuX.properties"

  /** A hakuX zip's marker: "backup" (this) or "saves" (SaveArchive), when made, and what it holds. */
  class Info(val kind: String, val created: Long, val states: Boolean, val caches: Boolean)

  private fun isCache(name: String) = name.matches(Regex("(?i)partition[345]|raw-partition[345]\\.bin"))

  /** The marker entry, first in a zip. */
  fun putMarker(zip: ZipOutputStream, info: Info) {
    val p = Properties()
    p["format"] = "1"
    p["kind"] = info.kind
    p["created"] = info.created.toString()
    p["states"] = info.states.toString()
    p["caches"] = info.caches.toString()
    zip.putNextEntry(ZipEntry(MARKER).apply { time = info.created })
    p.store(zip, "hakuX")
    zip.closeEntry()
  }

  /** A marker's contents, from its entry's stream. */
  fun parse(z: InputStream): Info {
    val p = Properties().apply { load(z) }
    return Info(p.getProperty("kind", ""), p.getProperty("created", "0").toLongOrNull() ?: 0,
                p.getProperty("states") == "true", p.getProperty("caches") == "true")
  }

  /** A zip's marker, or null when it isn't a hakuX zip. */
  fun info(input: InputStream): Info? = ZipInputStream(input.buffered()).use { z ->
    val e = z.nextEntry ?: return null
    if (e.name == MARKER) parse(z) else null
  }

  /** What a backup of native holds: (its name in the zip, the file or folder). */
  fun entries(native: File, states: Boolean, caches: Boolean): List<Pair<String, File>> {
    val out = ArrayList<Pair<String, File>>()
    fun walk(name: String, f: File) {
      out += name to f
      if (f.isDirectory) for (c in f.listFiles().orEmpty().sortedBy { it.name }) walk("$name/${c.name}", c)
    }
    val hdd = File(native, "hdd")
    out += "hdd" to hdd
    for (c in hdd.listFiles().orEmpty().sortedBy { it.name }) {
      if (caches || !isCache(c.name)) walk("hdd/${c.name}", c)
    }
    if (states) File(native, "states").takeIf { it.isDirectory }?.let { walk("states", it) }
    return out
  }

  /** The backup of native written to out. */
  fun write(out: OutputStream, native: File, states: Boolean, caches: Boolean, progress: XboxHdd.Progress): XboxHdd.Result {
    val list = entries(native, states, caches)
    val total = list.sumOf { (_, f) -> if (f.isFile) f.length() else 0L }
    var done = 0L
    var files = 0
    val buf = ByteArray(1 shl 16)
    ZipOutputStream(out.buffered(1 shl 16)).use { zip ->
      zip.setLevel(Deflater.BEST_SPEED)
      putMarker(zip, Info("backup", System.currentTimeMillis(), states, caches))
      for ((name, f) in list) {
        zip.putNextEntry(ZipEntry(if (f.isDirectory) "$name/" else name).apply { time = f.lastModified() })
        if (f.isFile) {
          f.inputStream().use { i ->
            while (true) {
              val n = i.read(buf)
              if (n < 0) break
              zip.write(buf, 0, n)
              done += n
              progress.update(done, total, name)
            }
          }
          files++
        }
        zip.closeEntry()
      }
    }
    return XboxHdd.Result(files, done, emptyList())
  }

  /**
   * The backup in input (size bytes, for the progress) restored over native: written aside first, then
   * swapped in for the disk and, if it has them, the savestates. Cache drives it doesn't have stay.
   */
  fun restore(input: InputStream, size: Long, native: File, progress: XboxHdd.Progress): XboxHdd.Result {
    native.mkdirs()
    val tmp = Files.createTempDirectory(native.toPath(), ".restore-").toFile()
    val stage = File(tmp, "stage").apply { mkdir() }
    val root = stage.canonicalPath + File.separator
    val incoming = File(tmp, "backup.zip")
    val dirTimes = ArrayList<Pair<File, Long>>()
    val seen = HashSet<String>()
    var files = 0
    var bytes = 0L
    var keepRecovery = false
    val buf = ByteArray(1 shl 16)
    try {
      input.use { source -> incoming.outputStream().buffered().use { output ->
        var copied = 0L
        var n = source.read(buf)
        while (n != -1) {
          output.write(buf, 0, n)
          copied += n
          progress.update(copied, size.coerceAtLeast(copied), incoming.name)
          n = source.read(buf)
        }
      } }
      val info = ZipFile(incoming).use { zip ->
        val list = zip.entries().asSequence().toList()
        val marker = list.firstOrNull()?.takeIf { it.name == MARKER && it.size in 1..4096 }
          ?: throw IOException("not a hakuX backup")
        val info = zip.getInputStream(marker).use(::parse)
        if (info.kind != "backup") throw IOException("not a hakuX backup")
        val total = list.sumOf { if (it.isDirectory) 0L else it.size.coerceAtLeast(0L) }
        for (e in list.drop(1)) {
          val name = e.name.replace('\\', '/').trimEnd('/')
          val f = File(stage, name)
          val underHdd = name == "hdd" || name.startsWith("hdd/")
          val underStates = name == "states" || name.startsWith("states/")
          if ((!underHdd && !(info.states && underStates)) || name.split('/').any { it == "." || it == ".." || it.isEmpty() } ||
              !f.canonicalPath.startsWith(root) || !seen.add(f.canonicalPath)) {
            throw IOException("Invalid or duplicate entry in backup")
          }
          if (e.isDirectory) {
            if (!f.isDirectory && !f.mkdirs()) throw IOException("Cannot stage a backup directory")
            if (e.time != -1L) dirTimes += f to e.time
          } else {
            if (name == "hdd" || name == "states") throw IOException("Backup root is not a directory")
            f.parentFile!!.mkdirs()
            val crc = CRC32()
            var length = 0L
            CheckedInputStream(zip.getInputStream(e), crc).use { entry ->
              f.outputStream().use { o ->
                while (true) {
                  val n = entry.read(buf)
                  if (n < 0) break
                  length += n
                  if (length > e.size) throw IOException("Invalid backup entry length")
                  o.write(buf, 0, n)
                  bytes += n
                  progress.update(bytes, total, name)
                }
              }
            }
            if (length != e.size || crc.value != e.crc) throw IOException("Corrupted backup entry")
            if (e.time != -1L) f.setLastModified(e.time)
            files++
          }
        }
        info
      }
      val hdd = File(stage, "hdd")
      if (!hdd.walkTopDown().any { it.isFile }) throw IOException("Backup has no Xbox HDD files")
      for ((d, t) in dirTimes.asReversed()) d.setLastModified(t)

      if (!info.caches && hdd.listFiles().orEmpty().any { isCache(it.name) }) {
        throw IOException("Backup contains undeclared cache drives")
      }
      fun install() {
        val originals = File(tmp, "originals").apply { mkdir() }
        val moved = ArrayList<Pair<File, File>>()
        fun move(from: File, to: File) {
          if (!from.renameTo(to)) throw IOException("Cannot move ${from.name} into place")
          moved += from to to
        }
        try {
          for (name in if (info.states) listOf("hdd", "states") else listOf("hdd")) {
            val current = File(native, name)
            if (current.exists()) move(current, File(originals, name))
            val replacement = File(stage, name)
            if (!replacement.isDirectory && !replacement.mkdir()) throw IOException("Cannot stage directory $name")
            move(replacement, current)
          }
          if (!info.caches) for (cache in File(originals, "hdd").listFiles().orEmpty().filter { isCache(it.name) }) {
            move(cache, File(native, "hdd/${cache.name}"))
          }
        } catch (error: Exception) {
          for ((from, to) in moved.asReversed()) {
            if (!to.renameTo(from)) keepRecovery = true
          }
          if (keepRecovery) throw IOException("Restore could not roll back completely. Backup data remains in ${tmp.name}.", error)
          throw error
        }
      }
      if (info.states) {
        val states = File(native, "states")
        com.rfandango.haku_x.data.SaveStateStore.locked(states) {
          if (states.listFiles().orEmpty().any { it.isDirectory &&
              com.rfandango.haku_x.data.SaveStateStore.protectedCount(it) > 0 }) {
            throw IOException("The backup would replace protected save slots")
          }
          install()
        }
      } else install()
    } finally {
      if (!keepRecovery) tmp.deleteRecursively()
    }
    return XboxHdd.Result(files, bytes, emptyList())
  }
}
