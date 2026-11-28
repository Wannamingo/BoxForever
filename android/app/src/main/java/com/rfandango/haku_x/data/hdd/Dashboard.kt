package com.rfandango.haku_x.data.hdd

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** The user's Xbox dashboard on the virtual C: drive, booted by the core without a disc. */
object Dashboard {
  const val URI = "hakux:dashboard"
  const val XBE = "xboxdash.xbe"
  private val capacity = XboxHdd.PARTS.first { it.index == 2 }.size

  fun cDrive(root: File) = XboxHdd.folder(root, 2)

  fun installed(root: File) = child(cDrive(root), XBE)?.isFile == true

  /** Unpack into a copy of C: so an invalid ZIP leaves the existing system files intact. */
  @Synchronized
  fun install(open: () -> InputStream, root: File, progress: XboxHdd.Progress): XboxHdd.Result {
    root.mkdirs()
    val drive = cDrive(root)
    val previous = File(root, "dashboard-previous")
    if (previous.isDirectory && !drive.exists()) move(previous, drive)
    val work = Files.createTempDirectory(root.toPath(), "dashboard-import-").toFile()
    try {
      val archive = File(work, "dashboard.zip")
      open().use { input ->
        archive.outputStream().use { output -> copy(input, capacity) { data, n -> output.write(data, 0, n) } }
      }
      val staged = File(work, "Partition2").apply { mkdir() }
      val result = extract(archive, drive, staged, progress)
      if (previous.exists() && !previous.deleteRecursively()) throw IOException("Cannot replace the previous C: copy")
      if (drive.exists()) move(drive, previous)
      try {
        move(staged, drive)
      } catch (failure: IOException) {
        if (previous.exists()) runCatching { move(previous, drive) }.exceptionOrNull()?.let(failure::addSuppressed)
        throw failure
      }
      previous.deleteRecursively()
      progress.update(result.bytes, result.bytes.coerceAtLeast(1), "")
      return result
    } finally {
      work.deleteRecursively()
    }
  }

  private fun extract(archive: File, drive: File, staged: File, progress: XboxHdd.Progress): XboxHdd.Result =
    ZipFile(archive).use { zip ->
      val all = zip.entries().asSequence().map { it to it.name.replace('\\', '/') }.toList()
      val prefix = all.filter { (entry, name) -> !entry.isDirectory && name.substringAfterLast('/').equals(XBE, true) }
        .minByOrNull { (_, name) -> name.length }?.second?.dropLast(XBE.length)
        ?: throw IOException("No $XBE in the ZIP")
      val entries = all.filter { (_, name) -> name.startsWith(prefix, ignoreCase = true) }
      val total = entries.sumOf { (entry, _) -> entry.size.coerceAtLeast(0) }
      if (total > capacity) throw IOException("Dashboard files exceed the size of C:")
      if (drive.exists() && !drive.copyRecursively(staged, overwrite = true)) throw IOException("Cannot copy C:")
      val skipped = mutableListOf<String>()
      var count = 0
      var bytes = 0L
      for ((entry, name) in entries) {
        val path = name.substring(prefix.length)
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) continue
        if (path.startsWith('/') || parts.any { it == "." || it == ".." || it.any { c -> c.isISOControl() || c == ':' } }) {
          skipped += entry.name
          continue
        }
        val out = resolve(staged, parts, entry.isDirectory)
        if (entry.isDirectory) continue
        progress.update(bytes, total.coerceAtLeast(1), path)
        val limit = capacity - bytes
        val crc = CRC32()
        val written = zip.getInputStream(entry).use { input ->
          out.outputStream().use { output ->
            copy(input, limit) { data, n ->
              output.write(data, 0, n)
              crc.update(data, 0, n)
            }
          }
        }
        if (written != entry.size || crc.value != entry.crc) throw IOException("Corrupt ZIP entry: $path")
        bytes += written
        if (entry.time > 0) out.setLastModified(entry.time)
        count++
      }
      val magic = child(staged, XBE)?.takeIf { it.isFile }?.inputStream()?.let { stream ->
        DataInputStream(stream).use { String(ByteArray(4).also(it::readFully), Charsets.US_ASCII) }
      }
      if (magic != "XBEH") throw IOException("The dashboard's $XBE is not an Xbox executable")
      XboxHdd.Result(count, bytes, skipped)
    }

  private fun copy(input: InputStream, limit: Long, write: (ByteArray, Int) -> Unit): Long {
    val buffer = ByteArray(1 shl 16)
    var total = 0L
    while (true) {
      val n = input.read(buffer)
      if (n < 0) return total
      total += n
      if (total > limit) throw IOException("Dashboard ZIP exceeds the size of C:")
      write(buffer, n)
    }
  }

  private fun move(from: File, to: File) = Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)

  private fun child(dir: File, name: String) = dir.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) }

  private fun resolve(top: File, parts: List<String>, directory: Boolean): File {
    var current = top
    parts.forEachIndexed { index, part ->
      current = child(current, part) ?: File(current, part)
      val needsDir = index != parts.lastIndex || directory
      if (needsDir && !current.isDirectory && !current.mkdir()) throw IOException("Cannot create ${parts.joinToString("/")}")
      if (!needsDir && current.isDirectory) throw IOException("A directory occupies ${parts.joinToString("/")}")
    }
    return current
  }
}
