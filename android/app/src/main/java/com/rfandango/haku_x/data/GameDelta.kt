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
      val header = ByteArray(48)
      var length = 0
      while (length < header.size) {
        val count = input.read(header, length, header.size - length)
        if (count <= 0) break
        length += count
      }
      GamePatchFormat.detect(header.copyOf(length))
    }

  class Preview(val patch: JmpPatch, val original: String, val crc: Long, val conflicts: List<String>,
    val catalog: JmpIndex.Row? = null, val replacing: Boolean = false)

  private fun conflicts(context: Context, disc: DiscInfo, replacing: String?): List<String> {
    val key = GameOverrides.gameKey(disc.titleId, disc.version, null)
    val enabled = ModChoices(context, key).snapshot()
    return ModCatalog.load(context, key, disc.regions).mods.filter { mod ->
      mod.id != replacing && enabled.mod(mod.id) && (mod.patches.any { ModFiles.key(it.first) == "default.xbe" } ||
        ModCatalog.paths(context, key, mod.id).any { ModFiles.key(it) == "default.xbe" })
    }.map { it.name }
  }

  fun preview(context: Context, uri: Uri, game: Game, disc: DiscInfo): Preview {
    val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open JMP")
    val patch = JmpPatch.parse(input.use { bounded(it, JmpPatch.MAX_PATCH) })
    return preview(context, game, disc, patch, null)
  }

  fun originalCrc(context: Context, game: Game): Long {
    val source = readSource(context, game.uri, listOf("default.xbe"))
    return java.util.zip.CRC32().apply { update(source) }.value
  }

  fun preview(context: Context, game: Game, disc: DiscInfo, patch: JmpPatch, row: JmpIndex.Row?): Preview {
    val source = readSource(context, game.uri, listOf("default.xbe"))
    val crc = patch.checkSource(source, disc.titleId, disc.version, disc.regions)
    val hash = digest(source, "SHA-256")
    val replacing = row?.let { UserModPack.PREFIX + it.modId(hash) }
    val key = GameOverrides.gameKey(disc.titleId, disc.version, null)
    val existing = replacing != null && UserModPack.mods(ModCatalog.userRoot(context), key).any { it.id == replacing }
    return Preview(patch, hash, crc, conflicts(context, disc, replacing), row, existing)
  }

  @Synchronized
  fun installJmp(context: Context, game: Game, disc: DiscInfo, preview: Preview, selected: Set<Int>, confirmed: Boolean) {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game first" }
    val patch = preview.patch
    require(confirmed || (!patch.needsConfirmation && preview.conflicts.isEmpty()))
    val source = readSource(context, game.uri, listOf("default.xbe"))
    val catalogId = preview.catalog?.modId(preview.original)
    val replacing = catalogId?.let { UserModPack.PREFIX + it }
    if (digest(source, "SHA-256") != preview.original || conflicts(context, disc, replacing) != preview.conflicts)
      throw JmpPatch.Invalid(JmpPatch.Problem.CHANGED)
    val output = patch.patched(source, selected, MAX_FILE, disc.titleId, disc.version, disc.regions)
    val labels = patch.records.filterIndexed { index, _ -> index in selected }.joinToString(" · ") { it.label }
    fun clean(s: String) = s.filterNot { it.isISOControl() || it == '\u2028' || it == '\u2029' }
    val name = clean(labels).take(100)
    val description = clean(listOf(patch.title, patch.region, patch.notes, labels).filter { it.isNotBlank() }
      .joinToString(" · ")).take(1024)
    val extra = "Author: " + clean(patch.author).take(128) + "\nDescription: " + description + "\n"
    val provenance = preview.catalog?.let { "JmpBlob: " + it.blob + "\n" }.orEmpty()
    save(context, disc, "default.xbe", preview.original, GamePatchFormat.JMP, output, name, extra + provenance, catalogId)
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
      GamePatchFormat.JMP -> error("JMP requires preview")
      GamePatchFormat.IPS -> BinaryPatch.ips(source, delta, MAX_FILE)
      GamePatchFormat.BPS -> BinaryPatch.bps(source, delta, MAX_FILE)
      GamePatchFormat.XDELTA -> {
        System.loadLibrary("boxforever_xdelta")
        decode(source, delta, MAX_FILE) ?: error("Patch rejected by xdelta3")
      }
    }
    require(destination.isNotEmpty()) { "The replacement file is empty" }
    save(context, disc, discPath, originalHash, format, destination)
  }

  private fun save(context: Context, disc: DiscInfo, discPath: String, originalHash: String,
    format: GamePatchFormat, destination: ByteArray, name: String = discPath.substringAfterLast('/'), extra: String = "", catalogId: String? = null) {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game first" }
    val targetKey = requireNotNull(ModFiles.key(discPath))
    val artifact = digest(destination, "SHA-256")
    val key = GameOverrides.gameKey(disc.titleId, disc.version, null)
    // Keep an existing xdelta mod's ID so reinstalling it does not create a duplicate.
    val id = catalogId ?: if (format == GamePatchFormat.XDELTA) "xdelta-" + artifact.take(16) else
      format.name.lowercase(Locale.ROOT) + "-" +
        digest("$targetKey\n$originalHash\n$artifact".toByteArray(), "SHA-256").take(32)
    val label = "${if (format == GamePatchFormat.XDELTA) "Xdelta" else format.label} · $name"

    // Install through the existing file-mod overlay; the actual disc is opened read-only.
    val zip = File.createTempFile("game-patch-", ".zip", context.cacheDir)
    try {
      ZipOutputStream(zip.outputStream()).use { output ->
        output.putNextEntry(ZipEntry(id + "/mod.txt"))
        output.write("Name: $label\nSourceDigest: $originalHash\n$extra".toByteArray(Charsets.UTF_8))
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
