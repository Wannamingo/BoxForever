package com.rfandango.haku_x.data

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.R
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object AutomaticCompatibilityReport {
  private val destination by lazy {
    CompatibilityWebReport.catalogUri(BuildConfig.COMPATIBILITY_REPORT_URL, BuildConfig.DEBUG)?.toASCIIString()
  }
  val available get() = destination != null
  private val io = Executors.newSingleThreadExecutor()
  private var rendererSession: String? = null
  private var rendererDescription: String? = null
  private val deviceDescription by lazy {
    ReportDeviceName.describe(Build.MANUFACTURER, Build.MODEL,
      vendorProperty("ro.product.vendor.manufacturer"), vendorProperty("ro.product.vendor.model"))
  }
  private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).callTimeout(20, TimeUnit.SECONDS).build()
  private val titleKey = Regex("([0-9A-F]{8})\\.(\\d{1,15})")
  private val settingsKeys = setOf("fps_limit", "render_scale", "uncapped", "fxaa", "upscale", "aspect",
    "horplus", "async_shaders", "prebuild_shaders", "screen_format", "pal60", "vblank50", "vblank60",
    "ram_requested", "ram_source", "read_timing_requested")

  fun outbox(context: Context) = ReportOutbox(File(context.noBackupFilesDir, "compatibility-reports"))

  private fun vendorProperty(name: String): String = runCatching {
    val process = ProcessBuilder("/system/bin/getprop", name).start()
    try {
      if (!process.waitFor(1, TimeUnit.SECONDS)) ""
      else process.inputStream.bufferedReader().use { it.readLine().orEmpty().take(100) }
    } finally { process.destroy() }
  }.getOrDefault("")

  data class Sample(
    val key: String, val name: String, val session: String, val durationSeconds: Long,
    val compatibility: CompatibilityStatus?, val settings: Map<String, String>,
    val frames: LongArray?, val problem: LongArray?, val speed: FloatArray?,
    val start: String, val format: String?, val postShader: Int?, val slangStatus: Int?,
  )

  internal fun payload(sample: Sample): String {
    val identity = titleKey.matchEntire(sample.key)?.groupValues
    val draft = JSONObject().put("schema_version", 1).put("game_name", sample.name.take(160))
      .put("title_id", identity?.get(1)?.takeUnless { it == "00000000" })
      .put("xbe_revision", identity?.get(2)).put("version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
      .put("device", "${Build.MANUFACTURER} ${Build.MODEL}".take(100))
      .put("android", Build.VERSION.RELEASE.take(30)).put("start", sample.start)
      .put("format", sample.format).put("ram_mb", sample.compatibility?.ramMb)
      .put("read_profile", sample.compatibility?.readProfile?.id)
    val scale = sample.settings["render_scale"]?.toDoubleOrNull()
    if (scale != null && scale.isFinite() && scale in 0.5..4.0 && scale * 4 % 1 == 0.0) draft.put("scale", scale)
    val telemetry = JSONObject().put("schema_version", 1).put("session_id", sample.session)
      .put("core_sha256", BuildConfig.COMPATIBILITY_CORE_SHA256)
      .put("package_id", BuildConfig.APPLICATION_ID).put("build_type", if (BuildConfig.DEBUG) "debug" else "release")
      .put("captured_at", Instant.now().toString()).put("duration_seconds", sample.durationSeconds.coerceAtLeast(0))
      .put("settings", JSONObject(sample.settings.filter { (key, value) ->
        key in settingsKeys && Regex("[a-zA-Z0-9_.+%:-]{1,40}").matches(value)
      }))
    sample.postShader?.takeIf { it in 0..100 }?.let { telemetry.put("post_shader", it) }
    sample.slangStatus?.takeIf { it in 0..100 }?.let { telemetry.put("slang_status", it) }
    val frames = sample.frames
    val metrics = PresentationMetrics.from(frames)
    if (metrics != null && frames != null) {
      metrics.guest?.takeIf { it.fpsMilli > 0 }?.let {
        telemetry.put("window_us", it.count * 1_000_000_000L / it.fpsMilli)
      }
      telemetry.put("guest_frames", frames[3]).put("displayed_frames", frames[6])
        .put("present_failures", frames[13] + frames[14] + frames[15])
      for ((key, intervals) in listOf("guest" to metrics.guest, "queued" to metrics.queued, "displayed" to metrics.displayed)) {
        intervals?.let {
          telemetry.put(key, JSONObject().put("interval_count", it.count).put("p95_us", it.p95Us)
            .put("p99_us", it.p99Us).put("max_us", it.maxUs).put("long_gaps", it.longGaps)
            .put("age_us", it.ageUs).put("fps_milli", it.fpsMilli))
        }
      }
    }
    sample.problem?.takeIf { it.size == 5 }?.let {
      telemetry.put("audio_short_callbacks", it[3]).put("audio_missing_samples", it[4])
    }
    sample.speed?.let { EmulationSpeed.read(it, 0).clockPercent }?.takeIf { it in 0f..10000f }?.let {
      telemetry.put("clock_percent", it.toDouble())
    }
    return JSONObject().put("schema_version", 2).put("client", "boxforever-android")
      .put("report_id", UUID.randomUUID().toString()).put("draft", draft).put("telemetry", telemetry).toString()
  }

  fun remember(context: Context, sample: Sample) {
    val app = context.applicationContext
    val report = payload(sample)
    io.execute {
      runCatching {
        val json = JSONObject(report)
        json.getJSONObject("draft").put("device", deviceDescription)
        if (rendererSession != sample.session) { rendererSession = sample.session; rendererDescription = null }
        if (rendererDescription == null) {
          rendererDescription = Logs.readGameReport(app, sample.key, ProblemReport::readEvidence)?.driver
        }
        rendererDescription?.let {
          json.getJSONObject("telemetry").put("vulkan", it.take(320))
          json.getJSONObject("draft").put("driver", it.take(100))
        }
        outbox(app).snapshot(sample.key, json.toString())
      }
    }
  }

  fun fingerprint(context: Context, uri: Uri?): String? = runCatching {
    if (uri == null || NetworkFolders.isNetwork(uri)) return@runCatching null
    val bytes = XboxDisc.open(context, uri) { it.file(listOf("default.xbe"), 32 * 1024 * 1024) }
      ?: return@runCatching null
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  }.getOrNull()

  fun prepareConfirmation(context: Context, key: String, fatalKind: Int?, xbeHash: String?,
    ready: (AlertDialog.Builder) -> Unit) {
    // The same executor saves samples, so a first report cannot overtake its snapshot.
    io.execute {
      val stored = runCatching { outbox(context).snapshot(key) }.getOrNull()
      Handler(Looper.getMainLooper()).post { ready(confirmation(context, key, fatalKind, xbeHash, stored)) }
    }
  }

  fun confirmation(context: Context, key: String, fatalKind: Int? = null, xbeHash: String? = null,
    stored: String? = runCatching { outbox(context).snapshot(key) }.getOrNull()): AlertDialog.Builder {
    val builder = AlertDialog.Builder(context).setTitle(R.string.compatibility_web_report_title)
    if (stored == null) return builder.setMessage(R.string.automatic_report_no_session)
      .setPositiveButton(android.R.string.ok, null)
    val json = JSONObject(stored)
    json.put("report_id", UUID.randomUUID().toString())
    xbeHash?.let { json.getJSONObject("telemetry").put("xbe_sha256", it) }
    fatalKind?.takeIf { it in 0..1000 }?.let { json.getJSONObject("telemetry").put("fatal_kind", it) }
    val report = json.toString()
    val draft = json.getJSONObject("draft")
    val stats = json.getJSONObject("telemetry")
    val text = buildString {
      appendLine(context.getString(R.string.automatic_report_consent))
      appendLine()
      appendLine(draft.optString("game_name"))
      appendLine("BoxForever ${draft.optString("version")}")
      appendLine("${draft.optString("device")} · Android ${draft.optString("android")}")
      if (draft.has("title_id")) appendLine("Title ID ${draft.getString("title_id")} · ${draft.optString("xbe_revision")}")
      if (draft.has("ram_mb")) appendLine("${draft.getInt("ram_mb")} MiB · ${draft.optString("read_profile")}")
      appendLine(context.getString(R.string.automatic_report_duration, stats.getLong("duration_seconds")))
      appendLine(context.getString(R.string.automatic_report_captured, stats.getString("captured_at")))
      for ((name, value) in listOf("Guest FPS" to stats.optJSONObject("guest"),
        "Displayed FPS" to stats.optJSONObject("displayed"))) {
        value?.let { appendLine("$name · ${it.getLong("fps_milli") / 1000.0}") }
      }
      stats.optString("vulkan").takeIf(String::isNotBlank)?.let(::appendLine)
      for (field in listOf("clock_percent", "audio_short_callbacks", "audio_missing_samples", "present_failures",
        "post_shader", "slang_status", "fatal_kind")) {
        if (stats.has(field)) appendLine("$field · ${stats.get(field)}")
      }
      appendLine()
      val settings = stats.optJSONObject("settings")
      settings?.keys()?.forEach { appendLine("$it · ${settings.getString(it)}") }
      appendLine("Core SHA-256 · ${stats.getString("core_sha256")}")
      if (stats.has("xbe_sha256")) appendLine("XBE SHA-256 · ${stats.getString("xbe_sha256")}")
    }
    val view = TextView(context).apply {
      this.text = text
      setTextIsSelectable(true)
      val padding = (20 * resources.displayMetrics.density).toInt()
      setPadding(padding, padding, padding, padding)
    }
    val body = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      addView(ScrollView(context).apply { addView(view) }, LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.52f).toInt()))
    }
    return builder.setView(body)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.automatic_report_send) { _, _ ->
        val app = context.applicationContext
        io.execute {
          val result = runCatching { outbox(app).enqueue(report); CompatibilityReportJob.schedule(app) }
          Handler(Looper.getMainLooper()).post {
            Toast.makeText(app, if (result.isSuccess) R.string.automatic_report_queued
              else R.string.automatic_report_save_failed, Toast.LENGTH_LONG).show()
          }
        }
      }
  }

  internal fun newCall(payload: String): Call {
    val endpoint = destination ?: throw IOException("Report endpoint unavailable")
    return http.newCall(Request.Builder().url(endpoint).header("X-BoxForever-Report", "1")
      .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build())
  }

  class Rejected : IOException()

  internal fun deliver(call: Call): String = call.execute().use { response ->
    if (response.code != 202) {
      if (response.code in 400..499 && response.code !in listOf(408, 429)) throw Rejected()
      if (response.code in 300..399) throw Rejected()
      throw IOException("Report delivery will retry")
    }
    val body = response.peekBody(1025).string()
    val id = runCatching { JSONObject(body).getString("id") }.getOrNull()
    if (body.length > 1024 || id == null ||
      !Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(id)) throw IOException("Invalid report receipt")
    id
  }
}
