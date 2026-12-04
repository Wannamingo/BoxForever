package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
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

  fun format(context: Context, uri: Uri): GamePatchFormat? =
    context.contentResolver.openInputStream(uri)?.use { input ->
      val header = ByteArray(5)
      var length = 0
      while (length < header.size) {
        val count = input.read(header, length, header.size - length)
        if (count <= 0) break
        length += count
      }
      GamePatchFormat.detect(header.copyOf(length))
    }

  @Synchronized
  fun install(context: Context, game: Game, disc: DiscInfo, path: String, expected: String, uri: Uri, format: GamePatchFormat) {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game first" }
    val parts = path.trim().split('/')
    val discPath = parts.joinToString("/")
    val targetKey = ModFiles.key(discPath)
    require(targetKey != null && path.length <= 250 && parts.all { it.isNotBlank() && it != "." && it != ".." && it.length <= 128 &&
      it.none { ch -> ch.code < 32 || ch in listOf('\\', '"', ':', '<', '>', '|', '?', '*') } }) {
      "Enter a path inside the disc"
    }
    val checksum = expected.trim().lowercase(Locale.ROOT)
    require((format == GamePatchFormat.BPS && checksum.isEmpty()) ||
      (checksum.length in setOf(40, 64) && checksum.all { it in '0'..'9' || it in 'a'..'f' })) {
      "Enter the SHA-1 or SHA-256 of the original file"
    }
    val source = readSource(context, game.uri, parts)
    val originalHash = digest(source, "SHA-256")
    if (checksum.isNotEmpty()) {
      val actual = if (checksum.length == 40) digest(source, "SHA-1") else originalHash
      require(actual == checksum) { "Original file checksum differs: " + actual }
    }
    val delta = context.contentResolver.openInputStream(uri)?.use { bounded(it, MAX_PATCH) }
      ?: error("Cannot read the patch file")
    require(GamePatchFormat.detect(delta) == format) { "The selected patch file changed" }
    val destination = when (format) {
      GamePatchFormat.IPS -> BinaryPatch.ips(source, delta, MAX_FILE)
      GamePatchFormat.BPS -> BinaryPatch.bps(source, delta, MAX_FILE)
      GamePatchFormat.XDELTA -> {
        System.loadLibrary("boxforever_xdelta")
        decode(source, delta, MAX_FILE) ?: error("Patch rejected by xdelta3")
      }
    }
    require(destination.isNotEmpty()) { "The replacement file is empty" }
    val artifact = digest(destination, "SHA-256")
    val key = GameOverrides.gameKey(disc.titleId, disc.version, null)
    // Keep an existing xdelta mod's ID so reinstalling it does not create a duplicate.
    val id = if (format == GamePatchFormat.XDELTA) "xdelta-" + artifact.take(16) else
      format.name.lowercase(Locale.ROOT) + "-" +
        digest("$targetKey\n$originalHash\n$artifact".toByteArray(), "SHA-256").take(32)
    val label = "${if (format == GamePatchFormat.XDELTA) "Xdelta" else format.label} · ${parts.last()}"

    // Install through the existing file-mod overlay; the actual disc is opened read-only.
    val zip = File.createTempFile("game-patch-", ".zip", context.cacheDir)
    try {
      ZipOutputStream(zip.outputStream()).use { output ->
        output.putNextEntry(ZipEntry(id + "/mod.txt"))
        output.write("Name: $label\nSourceDigest: $originalHash\n".toByteArray(Charsets.UTF_8))
        output.closeEntry()
        output.putNextEntry(ZipEntry(id + "/files/" + discPath))
        output.write(destination)
        output.closeEntry()
      }
      zip.inputStream().use { UserModPack.install(ModCatalog.userRoot(context), key, it) }
      ModChoices(context, key).enableFile(targetKey, UserModPack.PREFIX + id)
    } finally { zip.delete() }
  }

  fun sourceDigest(context: Context, uri: Uri, path: String): String =
    digest(readSource(context, uri, path.split('/')), "SHA-256")

  private fun readSource(context: Context, uri: Uri, parts: List<String>): ByteArray {
    val resolved = GameSources.resolve(context, uri)
    val original = if (!NetworkFolders.isNetwork(resolved) && GameDocuments.stat(context, resolved).directory) {
      var dir = resolved
      for ((index, name) in parts.withIndex()) {
        val child = GameDocuments.children(context, dir).firstOrNull { it.name.equals(name, ignoreCase = true) &&
          it.directory == (index < parts.lastIndex) } ?: error("File not found on the disc")
        dir = child.uri
      }
      context.contentResolver.openInputStream(dir)?.use { bounded(it, MAX_FILE) }
    } else XboxDisc.open(context, uri) { it.file(parts, MAX_FILE) }
    return original ?: error("Cannot read the original file")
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

  @JvmStatic private external fun decode(source: ByteArray, patch: ByteArray, limit: Int): ByteArray?
}
