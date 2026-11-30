package com.rfandango.haku_x.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.json.JSONObject

internal class HdTexturePack(private val context: Context, private val gameKey: String) {
  private val root = File(context.filesDir, "hd-textures")
  private val directory = File(root, gameKey)
  private val disabled = File(directory, "disabled")

  init {
    require(EDITION.matches(gameKey))
  }

  val installed: Boolean get() = directory.isDirectory
  val enabled: Boolean get() = installed && !disabled.exists()
  fun launchPath(): String? = directory.absolutePath.takeIf { enabled }

  fun setEnabled(value: Boolean) {
    check(installed)
    if (value) {
      check(!disabled.exists() || disabled.delete()) { "Cannot enable the texture pack" }
    } else {
      check(disabled.exists() || disabled.createNewFile()) { "Cannot disable the texture pack" }
    }
  }

  fun install(uri: Uri): Int {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game before installing a pack" }
    check(root.isDirectory || root.mkdirs())
    val work = java.nio.file.Files.createTempDirectory(root.toPath(), ".import-").toFile()
    try {
      val archive = File(work, "pack.zip")
      context.contentResolver.openInputStream(uri)?.use { input ->
        archive.outputStream().use { output ->
          readLimited(input, 64 * MIB) { bytes, size -> output.write(bytes, 0, size) }
        }
      } ?: error("Cannot open the texture pack")
      val next = File(work, "pack")
      check(next.mkdir())
      val count = ZipFile(archive).use { zip ->
        val entries = zip.entries().asSequence().take(130).toList()
        require(entries.size < 130 && entries.distinctBy { it.name }.size == entries.size) { "Invalid ZIP entries" }
        val manifest = JSONObject(zipBytes(zip, "manifest.json", 128 * 1024).toString(Charsets.UTF_8))
        require(manifest.getInt("version") == 1 && manifest.getString("game").equals(gameKey, ignoreCase = true)) {
          "This pack is for another game or revision"
        }
        val textures = manifest.getJSONArray("textures")
        require(textures.length() in 1..64) { "A pack must contain one to 64 textures" }
        val keys = linkedSetOf<String>()
        var byteCount = 0
        for (index in 0 until textures.length()) {
          val item = textures.getJSONObject(index)
          val key = item.getString("key")
          val match = KEY.matchEntire(key) ?: error("Invalid original texture key")
          val source = item.getString("file")
          require(PNG.matches(source)) { "Use a PNG filename at the root of the ZIP" }
          val output = File(next, "$key.bft")
          require(keys.add(key)) { "Duplicate texture key" }
          byteCount += prepareTexture(zipBytes(zip, source, 16 * MIB), match, output, 64 * MIB - byteCount)
        }
        File(next, "index.txt").writeText(keys.joinToString("\n", postfix = "\n") { "$it.bft" })
        keys.size
      }
      val previous = File(work, "previous")
      check(!installed || directory.renameTo(previous)) { "Cannot replace the installed pack" }
      if (!next.renameTo(directory)) {
        if (previous.exists() && !previous.renameTo(directory)) {
          error("Cannot restore the installed pack from ${previous.absolutePath}")
        }
        error("Cannot install the texture pack")
      }
      return count
    } finally {
      if (directory.exists() || !File(work, "previous").exists()) work.deleteRecursively()
    }
  }

  private fun prepareTexture(png: ByteArray, key: MatchResult, output: File, remaining: Int): Int {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, options)
    val width = options.outWidth
    val height = options.outHeight
    val oldWidth = key.groupValues[2].toInt()
    val oldHeight = key.groupValues[3].toInt()
    val scale = width / oldWidth
    require(options.outMimeType == "image/png" && width in 1..2048 && height in 1..2048 &&
      scale in 2..4 && width == oldWidth * scale && height == oldHeight * scale) {
      "A replacement must be a 2×, 3× or 4× PNG up to 2048 pixels per side"
    }
    val size = width * height * 4
    require(size <= remaining) { "Decoded texture pack exceeds 64 MiB" }
    options.inJustDecodeBounds = false
    options.inPremultiplied = false
    val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size, options) ?: error("Cannot decode PNG")
    try {
      val row = IntArray(width)
      val bytes = ByteBuffer.allocate(width * 4).order(ByteOrder.LITTLE_ENDIAN)
      FileOutputStream(output).buffered().use { stream ->
        stream.write(byteArrayOf('B'.code.toByte(), 'F'.code.toByte(), 'T'.code.toByte(), '1'.code.toByte()))
        stream.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(width).putInt(height).array())
        for (y in 0 until height) {
          bitmap.getPixels(row, 0, width, 0, y, width, 1)
          bytes.clear()
          for (pixel in row) bytes.putInt(pixel)
          stream.write(bytes.array())
        }
      }
    } finally {
      bitmap.recycle()
    }
    return size
  }

  private fun zipBytes(zip: ZipFile, name: String, limit: Int): ByteArray {
    val entry: ZipEntry = zip.getEntry(name) ?: error("Missing $name")
    require(!entry.isDirectory && entry.size in 1L..limit.toLong()) { "Invalid entry $name" }
    val bytes = ByteArrayOutputStream()
    val crc = CRC32()
    zip.getInputStream(entry).use { input ->
      readLimited(input, limit) { buffer, count ->
        bytes.write(buffer, 0, count)
        crc.update(buffer, 0, count)
      }
    }
    require(bytes.size().toLong() == entry.size && crc.value == entry.crc) { "Damaged entry $name" }
    return bytes.toByteArray()
  }

  private fun readLimited(input: InputStream, limit: Int, copy: (ByteArray, Int) -> Unit) {
    val buffer = ByteArray(64 * 1024)
    var total = 0
    while (true) {
      val count = input.read(buffer)
      if (count < 0) break
      total += count
      require(total <= limit) { "Texture pack entry is too large" }
      copy(buffer, count)
    }
  }

  companion object {
    fun launchPath(context: Context, gameKey: String): String? =
      if (EDITION.matches(gameKey)) HdTexturePack(context, gameKey).launchPath() else null

    private const val MIB = 1024 * 1024
    private val EDITION = Regex("[0-9A-F]{8}\\.[0-9]+")
    private val KEY = Regex("(06|07)-([1-9][0-9]{0,3})x([1-9][0-9]{0,3})-[0-9a-f]{32}")
    private val PNG = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,95}\\.png", RegexOption.IGNORE_CASE)
  }
}
