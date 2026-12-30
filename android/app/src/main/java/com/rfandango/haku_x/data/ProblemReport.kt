package com.rfandango.haku_x.data

import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.R
import java.io.BufferedReader
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal object ProblemReport {
  private const val TAG = "hakuX-report"
  private const val MAX_ERRORS = 24
  private val titleKey = Regex("([0-9A-F]{8})\\.(\\d+)")
  private val logLine = Regex("^(\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d+)\\s+(\\d+)\\s+\\d+\\s+([DIWEF])\\s+([\\w-]+)\\s*:\\s*(.*)$")
  private val bootStart = Regex("compat-v1: ([0-9a-f]{32}) start (auto|64|128) (auto|manual|savestate|session) (auto|on|off) (cold|savestate|guest_relaunch|calibration)")
  private val bootRam = Regex("compat-v1: ([0-9a-f]{32}) ram (64|128)")
  private val bootTiming = Regex("compat-v1: ([0-9a-f]{32}) timing (none|console|dvd_streaming) ([0-9a-f]{8})")
  private val sensitive = Regex("(?i)authorization|access.token|refresh.token|client.secret|bearer |oauth|password|cookie")
  private val locations = Regex("(?i)(?:https?://|content://|file://|/(?:storage|sdcard|mnt|data)/)\\S+")
  private val mvc2DvdLine = Regex("mvc2-dvd-v1 (boot|create|open|attributes|list) ([a-z0-9=/ A-Z_-]+)")
  private val vulkanFields = mapOf(
    "hakuX-hle-back" to mapOf(
      "vk: driver family " to "Vulkan driver family",
      "vk: active path: " to "Vulkan render path",
      "vk: framebuffer fetch: " to "Vulkan framebuffer fetch",
      "quirks: " to "Vulkan workarounds",
    ),
    "hakuX-hle-pipe" to mapOf(
      "vk: pipeline cache: " to "Vulkan pipeline cache",
      "vk: pipeline prebuild: " to "Vulkan prebuild",
    ),
  )

  data class Metrics(val count: Long, val p95Us: Long, val p99Us: Long, val audioShort: Long, val audioMissing: Long,
    val presentation: PresentationMetrics? = null) {
    fun fields() = "$count $p95Us $p99Us $audioShort $audioMissing"

    companion object {
      fun from(values: LongArray?, frames: LongArray? = null): Metrics? = if (values?.size == 5) {
        val presentation = PresentationMetrics.from(frames)
        val guest = presentation?.guest
        Metrics(guest?.count ?: values[0], guest?.p95Us ?: values[1], guest?.p99Us ?: values[2],
          values[3], values[4], presentation)
      } else null
    }
  }

  data class Run(val key: String, val format: String, val scale: String? = null, val ramMb: Int? = null,
    val metrics: Metrics? = null)
  data class Draft(val body: String, val file: File)

  internal data class CompatibilityEvidence(val id: String, val pid: String, val ramRequested: String,
    val ramSource: String, val readRequested: String, val launch: String, val ram: String? = null,
    val readProfile: String? = null, val xbeTitle: String? = null)

  internal data class Evidence(val driver: String?, val metrics: Metrics?, val errors: List<String>,
    val scale: String?, val ramMb: String?, val vulkan: Map<String, String>, val compatibility: CompatibilityEvidence?,
    val mvc2Dvd: List<String>)

  fun logId(key: String): String = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    .joinToString("") { "%02x".format(Locale.ROOT, it) }

  fun format(name: String?, folder: Boolean, fullIso: Boolean? = null): String {
    if (folder) return "XBE folder"
    return when (name?.substringAfterLast('.')?.lowercase(Locale.ROOT)) {
      "cci" -> "CCI"
      "cso" -> "CSO"
      "chd" -> "DVD CHD"
      "iso" -> when {
        name?.endsWith(".xiso.iso", true) == true || fullIso == false -> "XISO"
        fullIso == true -> "ISO (full dump)"
        else -> "ISO / XISO"
      }
      "xiso" -> "XISO"
      else -> "Unknown"
    }
  }

  fun record(metrics: Metrics?, scale: String?, ram: String?) {
    if (metrics != null) android.util.Log.i(TAG, "metrics: ${metrics.fields()}")
    metrics?.presentation?.let { android.util.Log.i(TAG, "frame-stats-v${it.logFields().substringBefore(' ')}: ${it.logFields()}") }
    if (scale != null || ram != null) android.util.Log.i(TAG, "display: ${scale ?: "unknown"} ${ram ?: "unknown"}")
  }

  internal fun readEvidence(reader: BufferedReader): Evidence {
    var device: String? = null
    var driver: String? = null
    var metrics: Metrics? = null
    var presentation: PresentationMetrics? = null
    var scale: String? = null
    var ram: String? = null
    var compatibility: CompatibilityEvidence? = null
    val vulkan = linkedMapOf<String, String>()
    val mvc2Dvd = linkedMapOf<String, String>()
    val errors = ArrayDeque<String>()
    reader.forEachLine { line ->
      val fields = logLine.matchEntire(line)?.groupValues ?: return@forEachLine
      val (time, pid, level, tag, raw) = fields.drop(1)
      if (!tag.startsWith("hakuX") || sensitive.containsMatchIn(raw)) return@forEachLine
      val message = (locations.find(raw)?.let { raw.substring(0, it.range.first) + "[path]" } ?: raw).take(320)
      if (tag == "hakuX-app") {
        bootStart.matchEntire(message)?.destructured?.let { (id, requestedRam, source, requestedRead, launch) ->
          compatibility = CompatibilityEvidence(id, pid, requestedRam, source, requestedRead, launch)
        }
      } else if (tag == "hakuX-native-io") {
        compatibility?.takeIf { it.pid == pid }?.let { current ->
          bootRam.matchEntire(message)?.destructured?.let { (id, effectiveRam) ->
            if (id == current.id) compatibility = current.copy(ram = effectiveRam)
          }
          bootTiming.matchEntire(message)?.destructured?.let { (id, profile, title) ->
            if (id == current.id) compatibility = current.copy(readProfile = profile, xbeTitle = title)
          }
        }
        if (raw.length <= 320) {
          mvc2DvdLine.matchEntire(raw)?.let { record ->
            val operation = record.groupValues[1]
            if (operation == "boot") mvc2Dvd.clear()
            if (operation == "boot" || "boot" in mvc2Dvd) mvc2Dvd[operation] = "$time $raw"
          }
        }
      }
      if (tag == "hakuX-hle-back") {
        if (message.startsWith("vk: device ")) device = message.substringBefore(" floor=").removePrefix("vk: ")
        if (message.startsWith("vk: driver \"")) driver = message.removePrefix("vk: driver ")
      }
      vulkanFields[tag]?.forEach { (prefix, label) ->
        if (message.startsWith(prefix)) vulkan[label] = message.removePrefix(prefix)
      }
      if (tag == TAG && message.startsWith("metrics: ")) {
        val values = message.removePrefix("metrics: ").split(' ').mapNotNull(String::toLongOrNull).toLongArray()
        Metrics.from(values)?.let { metrics = it }
      }
      if (tag == TAG && (raw.startsWith("frame-stats-v1: ") || raw.startsWith("frame-stats-v2: ")) && raw.length <= 2048) {
        val values = raw.substringAfter(": ").split(' ').mapNotNull(String::toLongOrNull).toLongArray()
        PresentationMetrics.from(values)?.let { presentation = it }
      }
      if (tag == TAG && message.startsWith("display: ")) {
        val display = message.removePrefix("display: ").split(' ')
        scale = display.firstOrNull()?.takeUnless { it == "unknown" }
        ram = display.getOrNull(1)?.takeIf { it == "64" || it == "128" }
      }
      if (level in setOf("W", "E", "F")) {
        if (errors.size == MAX_ERRORS) errors.removeFirst()
        errors.addLast("$time $level $tag: $message")
      }
    }
    return Evidence(listOfNotNull(device, driver).joinToString(" · ").ifEmpty { null },
      metrics?.copy(presentation = presentation), errors, scale, ram, vulkan, compatibility, mvc2Dvd.values.toList())
  }

  fun create(context: Context, run: Run): Draft {
    val evidence = Logs.readGameReport(context, run.key, ::readEvidence)
    val title = titleKey.matchEntire(run.key)?.groupValues
    val metrics = run.metrics ?: evidence?.metrics
    val body = buildString {
      appendLine("BoxForever ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
      appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
      appendLine("Title ID: ${title?.get(1) ?: "unknown"}")
      appendLine("Revision: ${title?.get(2) ?: "unknown"}")
      appendLine("Image format: ${run.format}")
      appendLine("Vulkan: ${evidence?.driver ?: "not recorded"}")
      evidence?.vulkan?.forEach { (label, value) -> appendLine("$label: $value") }
      appendLine("Render scale: ${run.scale ?: evidence?.scale ?: "not recorded"}")
      val compatibility = evidence?.compatibility
      if (compatibility == null) {
        appendLine("Xbox RAM (MiB): ${run.ramMb?.toString() ?: evidence?.ramMb ?: "not recorded"}")
      } else {
        appendLine("Xbox RAM (MiB): requested ${compatibility.ramRequested}, active ${compatibility.ram ?: "not recorded"}, source ${compatibility.ramSource}")
        appendLine("Read timing: requested ${compatibility.readRequested}, active ${compatibility.readProfile ?: "not recorded"}, policy 1")
        appendLine("Launch: ${compatibility.launch}, PID ${compatibility.pid}, loaded XBE title ${compatibility.xbeTitle ?: "not recorded"}")
      }
      if (title?.get(1) == "43430007") {
        val dvd = evidence?.mvc2Dvd.orEmpty()
        appendLine("Marvel vs. Capcom 2 DVD evidence (last recorded run):")
        if (dvd.isEmpty()) appendLine("Not recorded") else dvd.forEach { appendLine(it) }
      }
      appendLine()
      if (metrics != null) {
        if (metrics.count > 0) {
          appendLine("Guest front intervals (latest ${metrics.count}): p95 ${metrics.p95Us / 1000.0} ms, p99 ${metrics.p99Us / 1000.0} ms")
        } else appendLine("Guest front intervals: none measured")
        metrics.presentation?.let { sample ->
          fun reportSeries(source: String, intervals: PresentationMetrics.Intervals?) {
            if (intervals == null) return
            appendLine("$source at ${sample.sampleUs} us monotonic: count ${intervals.count}, " +
              "p95 ${intervals.p95Us / 1000.0} ms, p99 ${intervals.p99Us / 1000.0} ms, " +
              "max ${intervals.maxUs / 1000.0} ms, long gaps ${intervals.longGaps}, age ${intervals.ageUs / 1000.0} ms")
          }
          reportSeries("Guest front", sample.guest)
          reportSeries("Vulkan queued", sample.queued)
          reportSeries("Displayed (Vulkan actualPresentTime)", sample.displayed)
          appendLine("Frame counts: ${sample.lossSummary()}")
        }
        appendLine("Audio output gaps since launch: ${metrics.audioShort} callbacks, ${metrics.audioMissing} missing PCM frames")
        if (run.metrics == null) appendLine("Timing and audio are from the last recorded sample.")
      } else appendLine("Frame intervals and audio gaps: not recorded")
      appendLine()
      appendLine("Recent warnings and errors from this game:")
      val errors = evidence?.errors.orEmpty()
      if (errors.isEmpty()) appendLine("None available") else errors.forEach { appendLine(it) }
    }
    val directory = File(context.cacheDir, "problem-reports").apply { mkdirs() }
    val oldest = System.currentTimeMillis() - 86400000L
    directory.listFiles { file -> file.isFile && file.name.startsWith("BoxForever-report-") }.orEmpty()
      .filter { it.lastModified() < oldest }.forEach { it.delete() }
    val file = File.createTempFile("BoxForever-report-", ".zip", directory)
    try {
      ZipOutputStream(file.outputStream().buffered()).use { zip ->
        zip.putNextEntry(ZipEntry("report.txt"))
        zip.write(body.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
      }
    } catch (error: Exception) {
      file.delete()
      throw error
    }
    return Draft(body, file)
  }

  fun preview(context: Context, draft: Draft): AlertDialog.Builder = AlertDialog.Builder(context)
    .setTitle(R.string.problem_report_title).setMessage(draft.body)
    .setNegativeButton(android.R.string.cancel, null)
    .setPositiveButton(R.string.problem_report_share) { _, _ ->
      runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".game-media", draft.file)
        val send = Intent(Intent.ACTION_SEND).apply {
          type = "application/zip"
          putExtra(Intent.EXTRA_STREAM, uri)
          clipData = ClipData.newRawUri(draft.file.name, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, context.getString(R.string.problem_report_share)))
      }.onFailure { failure(context) }
    }

  fun failure(context: Context) {
    Toast.makeText(context, R.string.problem_report_failed, Toast.LENGTH_LONG).show()
  }
}
