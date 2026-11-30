package com.rfandango.haku_x.data.hdd

import android.content.Context
import android.net.Uri
import com.rfandango.haku_x.data.CalibrationStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipInputStream

/** Read installed Original Xbox DLC exported as an E:/TDATA/.../$c tree in ZIP format. */
internal class DlcArchive(private val context: Context, private val expectedTitleId: String) {
  data class Plan(val archive: File, val titles: Set<String>, val files: Int) : AutoCloseable {
    override fun close() { archive.delete() }
  }

  fun inspect(uri: Uri): Plan {
    val stage = File.createTempFile("xbox-dlc-", ".zip", context.cacheDir)
    try {
      context.contentResolver.openInputStream(uri)!!.use { input ->
        stage.outputStream().use { output ->
          val buffer = ByteArray(64 * 1024)
          var bytes = 0L
          while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            bytes += n
            require(bytes <= GameDataArchive.MAX_BYTES) { "DLC archive exceeds size limit" }
            output.write(buffer, 0, n)
          }
        }
      }
      val content = HashSet<String>()
      val scanned = HashSet<String>()
      val paths = HashSet<String>()
      var files = 0
      var total = 0L
      ZipInputStream(stage.inputStream().buffered()).use { zip ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
          val entry = zip.nextEntry ?: break
          val normalized = entry.name.replace('\\', '/').trimEnd('/')
          val components = normalized.split('/')
          val parts = if (components.first().equals("E", true)) components.drop(1) else components
          require(normalized.length in 1..1024 && components.all { it.isNotEmpty() &&
            it !in listOf(".", "..") && it.none { ch -> ch == ':' || ch.code < 32 } } &&
            paths.add(normalized.lowercase(Locale.ROOT)) && paths.size <= 40_000) { "Invalid DLC path" }
          if (entry.isDirectory) {
            require(parts.isEmpty() || parts.first().equals("TDATA", true)) { "Expected a TDATA DLC archive" }
            zip.closeEntry()
            continue
          }
          require(parts.size >= 5 && parts[0].equals("TDATA", true) && parts[1].equals(expectedTitleId, true) &&
            parts[2].equals("\$c", true)) { "DLC belongs to a different game or archive format" }
          val offer = parts[3].lowercase(Locale.ROOT)
          scanned.add(offer)
          val meta = parts.size == 5 && parts[4].equals(SaveResigner.CONTENT_META, true)
          val header = if (meta) ByteArrayOutputStream() else null
          while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            total += n
            require(total <= GameDataArchive.MAX_BYTES) { "DLC archive exceeds size limit" }
            if (header != null) {
              require(header.size() + n <= 1024 * 1024) { "DLC metadata exceeds size limit" }
              header.write(buffer, 0, n)
            }
          }
          if (header != null) {
            validateHeader(header.toByteArray())
            require(content.add(offer)) { "Duplicate DLC metadata" }
          }
          files++
          zip.closeEntry()
        }
      }
      require(content.isNotEmpty() && content == scanned) { "Every DLC offer needs ContentMeta.xbx" }
      return Plan(stage, content, files)
    } catch (error: Exception) {
      stage.delete()
      throw error
    }
  }

  fun install(plan: Plan): Int {
    check(CalibrationStore.activeGame(context) == null) { "Close the running game first" }
    val e = XboxHdd.folder(HddStore(context).root, 1)
    return GameDataArchive.restore(plan.archive, e, expectedTitleId) { staged, files ->
      val resigner = ConsoleFiles(context).resigner()
      if (resigner != null) resigner.resign(staged, files.written) { null }
    }.files
  }

  private fun validateHeader(data: ByteArray) {
    require(data.size >= 0x28) { "Truncated ContentMeta.xbx" }
    val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    require(header.getInt(0x18) in 0x28..data.size &&
      (header.getInt(0x24).toLong() and 0xffffffffL) == expectedTitleId.toLong(16)) {
      "ContentMeta.xbx belongs to a different game or is damaged"
    }
  }
}
