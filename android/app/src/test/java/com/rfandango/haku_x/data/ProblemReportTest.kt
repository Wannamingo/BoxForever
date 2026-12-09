package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemReportTest {
  @Test fun identifiesSourceFormatAndKeepsRevisionsSeparate() {
    assertEquals("XBE folder", ProblemReport.format("default.xbe", folder = true))
    assertEquals("CSO", ProblemReport.format("game.1.cso", folder = false))
    assertEquals("XISO", ProblemReport.format("game.iso", folder = false, fullIso = false))
    assertEquals("ISO (full dump)", ProblemReport.format("game.iso", folder = false, fullIso = true))
    assertNotEquals(ProblemReport.logId("4D4A0012.1"), ProblemReport.logId("4D4A0012.2"))
  }

  @Test fun liveReportUsesCapturedGuestIntervalsWhenTheLiveSeriesIsEmpty() {
    val frames = LongArray(46).apply {
      this[0] = 1
      this[22] = 1
      this[23] = 3
      this[24] = 133000
      this[25] = 133000
    }
    val metrics = requireNotNull(ProblemReport.Metrics.from(longArrayOf(0, 0, 0, 4, 56), frames))
    assertEquals("3 133000 133000 4 56", metrics.fields())
  }

  @Test fun exportsLatestObservationsAndFiltersPrivateWarnings() {
    val log = """
      12-02 10:00:00.001 100 101 I hakuX-hle-back: vk: device "Mali-G615" api 1.3.247 driver 0x42 floor=ok
      12-02 10:00:00.002 100 101 I hakuX-hle-back: vk: driver "Arm" (id 9) r44p1
      12-02 10:00:00.002 100 101 I hakuX-hle-back: vk: driver family Arm system
      12-02 10:00:00.003 100 101 I hakuX-report: display: 1.25 128
      12-02 10:00:01.001 100 100 I hakuX-report: metrics: 600 22000 36000 2 24
      12-02 10:00:04.001 100 100 I hakuX-report: metrics: 600 24000 41000 4 56
      12-02 10:00:05.001 100 101 E hakuX-app: open failed /storage/emulated/0/test-game.iso
      12-02 10:00:06.001 100 101 W hakuX-app: OAuth token must never be copied
      12-02 10:00:06.002 100 101 E OtherApp: custom error
    """.trimIndent()
    val evidence = ProblemReport.readEvidence(log.reader().buffered())
    assertEquals("device \"Mali-G615\" api 1.3.247 driver 0x42 · \"Arm\" (id 9) r44p1", evidence.driver)
    assertEquals(ProblemReport.Metrics(600, 24000, 41000, 4, 56), evidence.metrics)
    assertEquals("1.25", evidence.scale)
    assertEquals("128", evidence.ramMb)
    assertEquals(1, evidence.errors.size)
    assertTrue(evidence.errors.single().endsWith("open failed [path]"))
    assertNull(ProblemReport.Metrics.from(longArrayOf(12, 34)))
  }
}
