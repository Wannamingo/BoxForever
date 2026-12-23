package com.rfandango.haku_x.data

import androidx.annotation.StringRes
import com.rfandango.haku_x.R
import org.json.JSONArray
import org.json.JSONObject

/** All times are relative to the end of the captured window. */
internal class FrameDiagnostics private constructor(
  val bucketUs: Int,
  val peaks: List<IntArray>,
  val incidents: List<Incident>,
  val generation: Generation?,
) {
  enum class Cause(val code: Int, val reportName: String, @StringRes val label: Int) {
    UNKNOWN(0, "unknown", R.string.frame_diag_unknown),
    PIPELINE(1, "pipeline_compilation", R.string.frame_diag_pipeline),
    GPU(2, "gpu_wait", R.string.frame_diag_gpu),
    RENDER(3, "renderer", R.string.frame_diag_renderer),
    DISC(4, "disc_reads", R.string.frame_diag_disc),
    JIT(5, "jit", R.string.frame_diag_jit),
    GUEST(6, "guest_cpu", R.string.frame_diag_guest_cpu),
    PRESENTATION(7, "presentation", R.string.frame_diag_presentation),
    SCHEDULING(8, "cpu_scheduling", R.string.frame_diag_scheduling),
  }

  data class Incident(val ageUs: Int, val durationUs: Int, val cause: Cause)

  enum class GenerationState(val reportName: String, @StringRes val label: Int) {
    OFF("off", R.string.fg_diag_off),
    WARMING_UP("warming_up", R.string.fg_diag_warming),
    GPU_BUDGET("gpu_budget", R.string.fg_diag_budget),
    TURNING("turning", R.string.fg_diag_turning),
    ACTIVE("active", R.string.fg_diag_active),
    UNAVAILABLE("unavailable", R.string.fg_diag_unavailable),
  }

  data class FrameCounts(val originals: Int, val generated: Int, val fallback: Int, val unresolved: Int) {
    val total get() = originals + generated + fallback + unresolved
    fun json() = JSONObject().put("original", originals).put("generated", generated)
      .put("fallback", fallback).put("unresolved", unresolved)
  }

  data class Generation(
    val state: GenerationState,
    val queued: FrameCounts,
    val shown: FrameCounts?,
    val gpuSamples: Int,
    val gpuMeanUs: Int,
    val gpuMaxUs: Int,
  ) {
    fun json() = JSONObject().put("state", state.reportName)
      .put("queued", queued.json()).put("shown", shown?.json() ?: JSONObject.NULL)
      .put("gpu_samples", gpuSamples).put("gpu_mean_us", if (gpuSamples > 0) gpuMeanUs else JSONObject.NULL)
      .put("gpu_max_us", if (gpuSamples > 0) gpuMaxUs else JSONObject.NULL)
  }

  val windowUs get() = bucketUs * peaks.first().size
  val hasSamples get() = peaks.any { series -> series.any { it > 0 } }

  /** Allowlist only: no game or device data, paths, clock time, or free-form native text. */
  fun export(metrics: PresentationMetrics?, liveEnabled: Boolean): ByteArray {
    val timings = JSONObject()
    val stats = listOf(metrics?.guest, metrics?.queued, metrics?.displayed)
    for ((index, key) in listOf("guest", "queued", "displayed").withIndex()) {
      val samples = peaks[index]
      val buckets = JSONArray()
      for (peak in samples) if (peak == 0) buckets.put(JSONObject.NULL) else buckets.put(peak)
      val series = JSONObject().put("available", samples.any { it > 0 }).put("bucket_peak_us", buckets)
      stats[index]?.takeIf { it.count > 0 }?.let {
        series.put("interval_count", it.count).put("p95_us", it.p95Us).put("p99_us", it.p99Us)
          .put("max_us", it.maxUs).put("long_gaps", it.longGaps)
      }
      timings.put(key, series)
    }
    val events = JSONArray()
    for (event in incidents) {
      events.put(JSONObject().put("age_us", event.ageUs).put("duration_us", event.durationUs)
        .put("likely_cause", event.cause.reportName))
    }
    return JSONObject().put("schema_version", if (generation == null) 1 else 2).put("window_us", windowUs)
      .put("bucket_width_us", bucketUs).put("live_enabled", liveEnabled).put("timings", timings).put("incidents", events)
      .apply { generation?.let { put("zerofg", it.json()) } }.toString(2).encodeToByteArray()
  }

  companion object {
    private const val SERIES_COUNT = 3
    private const val HEADER_LENGTH = 4
    private const val INCIDENT_LENGTH = 3
    private const val GENERATION_LENGTH = 13

    fun from(values: IntArray?): FrameDiagnostics? {
      if (values == null || values.size < HEADER_LENGTH || values[0] !in 1..2) return null
      val hasGeneration = values[0] == 2
      val bucketUs = values[1]
      val bucketCount = values[2]
      val eventCount = values[3]
      if (bucketUs !in 1..100_000 || bucketCount !in 1..128 || eventCount !in 0..16) return null
      val eventOffset = HEADER_LENGTH + SERIES_COUNT * bucketCount
      val generationOffset = eventOffset + eventCount * INCIDENT_LENGTH
      if (values.size != generationOffset + (if (hasGeneration) GENERATION_LENGTH else 0)) return null
      val peaks = List(SERIES_COUNT) { index ->
        val start = HEADER_LENGTH + index * bucketCount
        values.copyOfRange(start, start + bucketCount)
      }
      val incidents = List(eventCount) { index ->
        val start = eventOffset + index * INCIDENT_LENGTH
        val cause = Cause.entries.firstOrNull { it.code == values[start + 2] } ?: Cause.UNKNOWN
        Incident(values[start], values[start + 1], cause)
      }.filter { it.ageUs in 0 until bucketUs * bucketCount && it.durationUs > 0 }.sortedByDescending { it.ageUs }
      val generation = if (hasGeneration) {
        val offset = generationOffset
        val state = GenerationState.entries.getOrNull(values[offset]) ?: return null
        if (values[offset + 1] !in 0..1 || (offset + 2 until values.size).any { values[it] < 0 }) return null
        Generation(state,
          FrameCounts(values[offset + 2], values[offset + 4], values[offset + 5], values[offset + 6]),
          if (values[offset + 1] == 1) {
            FrameCounts(values[offset + 3], values[offset + 7], values[offset + 8], values[offset + 9])
          } else null,
          values[offset + 10], values[offset + 11], values[offset + 12])
      } else null
      return FrameDiagnostics(bucketUs, peaks, incidents, generation)
    }
  }
}
