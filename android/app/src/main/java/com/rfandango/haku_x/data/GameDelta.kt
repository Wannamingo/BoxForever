package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object GameDelta {
  private const val MAX_FILE = 64 * 1024 * 1024
  private const val MAX_PATCH = 32 * 1024 * 1024
  private val sha1ByGtaTitle = mapOf(
    0x545400A3L to "10efb868f13d6944aa6684a52cac5156393f14c5",
    0x54540082L to "1ceae5be753b3675ce8c5c79d7f496dfc0ad597d",
    0x545400A4L to "f0ed7d693c5b9b579ffef38cf40ae0efae6a71d3",
    0x54540086L to "7a424b08e79a4feba39ec8acf2168c6c94bc0b5a",
  )

  fun defaultHash(title: Long) = sha1ByGtaTitle[title].orEmpty()

  fun install(context: Context, game: Game, disc: DiscInfo, path: String, expected: String, uri: Uri): String {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game first" }
    val parts = path.trim().split('/')
    require(path.length <= 250 && parts.all { it.isNotBlank() && it != "." && it != ".." && it.length <= 128 &&
      it.none { ch -> ch.code < 32 || ch in listOf('\\', '"', ':', '<', '>', '|', '?', '*') } }) {
      "Enter a path inside the disc"
    }
    val checksum = expected.trim().lowercase(Locale.ROOT)
    require(checksum.length in setOf(40, 64) && checksum.all { it in '0'..'9' || it in 'a'..'f' }) {
      "Enter the SHA-1 or SHA-256 of the original file"
    }
    val original = if (game.kind == GameKind.FOLDER) {
      var dir = game.uri
      for ((index, name) in parts.withIndex()) {
        val child = GameDocuments.children(context, dir).firstOrNull { it.name.equals(name, ignoreCase = true) &&
          it.directory == (index < parts.lastIndex) } ?: error("File not found on the disc")
        dir = child.uri
      }
      context.contentResolver.openInputStream(dir)?.use { bounded(it, MAX_FILE) }
    } else XboxDisc.open(context, game.uri) { it.file(parts, MAX_FILE) }
    val source = original ?: error("Cannot read the original file")
    val from = digest(source, if (checksum.length == 40) "SHA-1" else "SHA-256")
    require(from == checksum) { "Original file checksum differs: " + from }
    val delta = context.contentResolver.openInputStream(uri)!!.use { bounded(it, MAX_PATCH) }
    val destination = decodeChecked(source, delta)
    val artifact = digest(destination, "SHA-256")
    val key = GameOverrides.gameKey(disc.titleId, disc.version, null)
    val id = "xdelta-" + artifact.take(16)
    val label = if (disc.titleId in sha1ByGtaTitle && parts.joinToString("/").equals("default.xbe", true))
      "Xdelta · default.xbe" else "Xdelta · " + parts.last()

    // Install through the existing file-mod overlay; the actual disc is opened read-only.
    val zip = java.io.File.createTempFile("game-xdelta-", ".zip", context.cacheDir)
    try {
      ZipOutputStream(zip.outputStream()).use { output ->
        output.putNextEntry(ZipEntry(id + "/mod.txt"))
        output.write(("Name: " + label + "\nDescription: Source checksum " + checksum + "\n")
          .toByteArray(Charsets.UTF_8))
        output.closeEntry()
        output.putNextEntry(ZipEntry(id + "/files/" + parts.joinToString("/")))
        output.write(destination)
        output.closeEntry()
      }
      zip.inputStream().use { UserModPack.install(ModCatalog.userRoot(context), key, it) }
      ModChoices(context, key).setMod(UserModPack.PREFIX + id, true)
    } finally { zip.delete() }
    return artifact
  }

  private fun bounded(input: InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
      val n = input.read(buffer)
      if (n < 0) break
      require(out.size() <= limit - n) { "Input exceeds the patch limit" }
      out.write(buffer, 0, n)
    }
    return out.toByteArray()
  }

  private fun digest(data: ByteArray, algorithm: String): String =
    MessageDigest.getInstance(algorithm).digest(data).joinToString("") { "%02x".format(it) }

  private fun decodeChecked(source: ByteArray, patch: ByteArray): ByteArray {
    require(patch.size >= 4 && patch[0] == 0xd6.toByte() && patch[1] == 0xc3.toByte() &&
      patch[2] == 0xc4.toByte() && patch[3] == 0.toByte()) { "Not an xdelta3 patch" }
    System.loadLibrary("boxforever_xdelta")
    return decode(source, patch, MAX_FILE) ?: error("Patch rejected by xdelta3")
  }

  @JvmStatic private external fun decode(source: ByteArray, patch: ByteArray, limit: Int): ByteArray?
}
