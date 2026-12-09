package com.rfandango.haku_x.data.hdd

import android.content.Context
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale

/** Snapshots of a single title's E:\UDATA tree. The guest and snapshot commits share the HDD lock. */
internal object UserDataArchive {
  val titleId = Regex("[0-9A-F]{8}")
  private val backupName = Regex("\\.udata-previous-([0-9A-F]{8})")

  private fun lockFile(context: Context) = File(context.filesDir, ".guest-hdd.lock")
  fun partition(context: Context) = XboxHdd.folder(HddStore(context).root, 1)

  fun <T> withGuest(context: Context, action: () -> T): T =
    RandomAccessFile(lockFile(context), "rw").use { file ->
      file.channel.lock().use {
        recover(partition(context))
        action()
      }
    }

  fun <T> withStoppedGuest(context: Context, action: (File) -> T): T? =
    RandomAccessFile(lockFile(context), "rw").use { file ->
      val lock = try { file.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
      lock?.use {
        val e = partition(context)
        recover(e)
        action(e)
      }
    }

  private fun child(parent: File, name: String): File =
    parent.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: File(parent, name)

  private fun title(e: File, id: String): File {
    require(titleId.matches(id))
    val area = child(e, "UDATA")
    val source = child(area, id.lowercase(Locale.ROOT))
    require(!Files.isSymbolicLink(area.toPath()) && !Files.isSymbolicLink(source.toPath()))
    return source
  }

  /** Hash the FATX paths and contents, independent of host mtimes and ZIP compression. */
  fun version(e: File, id: String): String? {
    val source = title(e, id)
    if (!source.isDirectory) return null
    val sha = MessageDigest.getInstance("SHA-256")
    val sink = object : OutputStream() {
      override fun write(value: Int) = Unit
      override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
    }
    val output = DataOutputStream(DigestOutputStream(sink, sha))
    var count = 0
    var bytes = 0L
    var entries = 0
    fun visit(dir: File, path: String, depth: Int) {
      require(depth <= 64) { "UDATA directory is too deep" }
      val names = HashSet<String>()
      for (file in checkNotNull(dir.listFiles()).sortedBy { it.name.lowercase(Locale.ROOT) }) {
        val name = file.name.lowercase(Locale.ROOT)
        require(++entries <= 40_000 && names.add(name) && !Files.isSymbolicLink(file.toPath()))
        val relative = "$path/$name"
        output.writeUTF(relative)
        output.writeBoolean(file.isDirectory)
        if (file.isDirectory) visit(file, relative, depth + 1)
        else {
          require(file.isFile)
          val length = file.length()
          bytes += length
          require(bytes <= GameDataArchive.MAX_BYTES) { "UDATA exceeds the backup limit" }
          output.writeLong(length)
          check(file.inputStream().use { it.copyTo(output) } == length)
          count++
        }
      }
    }
    visit(source, "", 0)
    return sha.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }.takeIf { count != 0 }
  }

  fun write(e: File, id: String, target: File) {
    val count = target.outputStream().use { SaveArchive.write(it, listOf(SaveArchive.Pick(title(e, id)))) }
    check(count > 0) { "UDATA contains no files" }
  }

  /** The temporary tree uses the same filesystem as the guest disk, including on adoptable storage. */
  fun stage(e: File, id: String, archive: File, expected: String): File {
    val parent = checkNotNull(e.parentFile).apply { mkdirs() }
    val staged = Files.createTempDirectory(parent.toPath(), ".udata-restore-").toFile()
    try {
      val result = archive.inputStream().use { SaveArchive.extract(it, staged, id, GameDataArchive.MAX_BYTES, userDataOnly = true) }
      require(result.skipped.isEmpty() && version(staged, id) == expected) { "UDATA archive contents do not match" }
      return staged
    } catch (error: Exception) {
      staged.deleteRecursively()
      throw error
    }
  }

  fun install(e: File, id: String, staged: File) {
    val destination = title(e, id)
    val previous = backup(e, id)
    destination.parentFile?.mkdirs()
    check(!previous.exists())
    if (destination.exists()) move(destination, previous)
    try {
      move(title(staged, id), destination)
    } catch (error: Exception) {
      if (previous.exists()) move(previous, destination)
      throw error
    }
    previous.deleteRecursively()
  }

  private fun backup(e: File, id: String) = File(e.parentFile, ".udata-previous-$id")

  private fun recover(e: File) {
    for (previous in e.parentFile?.listFiles().orEmpty()) {
      val id = backupName.matchEntire(previous.name)?.groupValues?.get(1) ?: continue
      val destination = title(e, id)
      if (destination.exists()) previous.deleteRecursively() else move(previous, destination)
    }
  }

  private fun move(from: File, to: File) { Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE) }
}
