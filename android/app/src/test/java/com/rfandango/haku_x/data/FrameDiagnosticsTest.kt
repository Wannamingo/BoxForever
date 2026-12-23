package com.rfandango.haku_x.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameDiagnosticsTest {
  @Test fun recentFramesSerializeOnlyRelativeTimingsAndFixedCauses() {
    val frame = requireNotNull(FrameDiagnostics.from(intArrayOf(
      1, 80_000, 2, 2, 33_100, 91_500, 33_100, 33_300, 0, 0,
      7_000, 91_500, 1, 11_000, 35_000, 999,
    )))
    val report = JSONObject(frame.export(null, liveEnabled = true).decodeToString())
    assertEquals(setOf("schema_version", "window_us", "bucket_width_us", "live_enabled", "timings", "incidents"),
      report.keys().asSequence().toSet())
    assertTrue(report.getBoolean("live_enabled"))
    val timings = report.getJSONObject("timings")
    assertEquals(91_500, timings.getJSONObject("guest").getJSONArray("bucket_peak_us").getInt(1))
    val screen = timings.getJSONObject("displayed")
    assertFalse(screen.getBoolean("available"))
    assertTrue(screen.getJSONArray("bucket_peak_us").isNull(0))
    val events = report.getJSONArray("incidents")
    assertEquals("unknown", events.getJSONObject(0).getString("likely_cause"))
    assertEquals("pipeline_compilation", events.getJSONObject(1).getString("likely_cause"))
    assertEquals(7_000, events.getJSONObject(1).getInt("age_us"))
  }

  @Test fun rejectsTruncatedSnapshotsAndDropsEventsOutsideTheWindow() {
    assertNull(FrameDiagnostics.from(intArrayOf(1, 80_000, 1, 1, 0, 0, 0, 0)))
    val frame = requireNotNull(FrameDiagnostics.from(intArrayOf(
      1, 80_000, 1, 1, 0, 0, 0, 80_000, 50_000, 2,
    )))
    assertFalse(frame.hasSamples)
    assertTrue(frame.incidents.isEmpty())
  }

  @Test fun generationCountsKeepFallbacksAndMissingDisplayTelemetrySeparate() {
    val prefix = intArrayOf(2, 80_000, 1, 0, 33_100, 33_300, 0)
    val fg = intArrayOf(4, 0, 5, 0, 4, 1, 2, 0, 0, 0, 3, 5400, 7000)
    val frame = requireNotNull(FrameDiagnostics.from(prefix + fg))
    val report = JSONObject(frame.export(null, liveEnabled = true).decodeToString())
    assertEquals(2, report.getInt("schema_version"))
    val section = report.getJSONObject("zerofg")
    val queued = section.getJSONObject("queued")
    assertEquals(5, queued.getInt("original"))
    assertEquals(4, queued.getInt("generated"))
    assertEquals(1, queued.getInt("fallback"))
    assertEquals(2, queued.getInt("unresolved"))
    assertTrue(section.isNull("shown"))
    assertEquals(5400, section.getInt("gpu_mean_us"))
    assertNull(FrameDiagnostics.from(prefix + fg.dropLast(1).toIntArray()))
  }
}
