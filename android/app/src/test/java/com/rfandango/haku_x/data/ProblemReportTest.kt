package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProblemReportTest {
  @Test fun startupRecordsAreConfirmedBeforeVideoAndBelongToOneBoot() {
    val old = "1".repeat(32)
    val current = "a".repeat(32)
    val prefix = """
      12-02 10:00:00.001 100 101 I hakuX-app: compat-v1: $old start auto auto on cold
      12-02 10:00:00.002 100 101 I hakuX-native-io: compat-v1: $old ram 128
      12-02 10:00:00.003 100 101 I hakuX-native-io: compat-v1: $old timing console 5553001d
      12-02 10:00:01.001 200 200 I hakuX-app: compat-v1: $current start 128 savestate off savestate
      12-02 10:00:01.002 200 201 I hakuX-native-io: compat-v1: $old timing console 5553001d
      12-02 10:00:01.003 100 101 I hakuX-native-io: compat-v1: $current ram 128
    """.trimIndent()
    val startup = requireNotNull(ProblemReport.readEvidence(prefix.reader().buffered()).compatibility)
    assertEquals("200", startup.pid)
    assertEquals("128", startup.ramRequested)
    assertEquals("savestate", startup.ramSource)
    assertEquals("off", startup.readRequested)
    assertNull(startup.ram)
    assertNull(startup.readProfile)
    val log = prefix + "\n" + """
      12-02 10:00:01.004 200 201 I hakuX-native-io: compat-v1: $current ram 64
      12-02 10:00:01.005 200 201 I hakuX-native-io: compat-v1: $current timing none 5553001d
    """.trimIndent()
    val confirmed = requireNotNull(ProblemReport.readEvidence(log.reader().buffered()).compatibility)
    assertEquals("64", confirmed.ram)
    assertEquals("none", confirmed.readProfile)
    assertEquals("5553001d", confirmed.xbeTitle)
  }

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

  @Test fun exportsStructuredVulkanStartupRecordsInsteadOfRawCachePaths() {
    val log = """
      12-02 10:00:00.001 100 101 I hakuX-hle-back: vk: active path: api=1.3+ rendering=dynamic cache_uuid=0123456789abcdef0123456789abcdef
      12-02 10:00:00.002 100 101 I hakuX-hle-back: vk: framebuffer fetch: copy fallback
      12-02 10:00:00.003 100 101 I hakuX-hle-pipe: pipeline cache /data/user/0/private/file.bin: 555 bytes
      12-02 10:00:00.004 100 101 I hakuX-hle-pipe: vk: pipeline cache: source=disk bytes=555 header=different-uuid creation=with-input
      12-02 10:00:00.005 100 101 I hakuX-hle-pipe: vk: pipeline prebuild: state=done recorded=8 attempted=8 ready=8 cache_only=0 full_build_attempts=8 failed=0 time_ms=86
      12-02 10:00:00.006 100 101 I OtherApp: vk: pipeline cache: ignored
    """.trimIndent()
    val evidence = ProblemReport.readEvidence(log.reader().buffered())
    assertEquals("copy fallback", evidence.vulkan["Vulkan framebuffer fetch"])
    assertTrue(evidence.vulkan.getValue("Vulkan render path").contains("cache_uuid=0123456789abcdef0123456789abcdef"))
    assertEquals("source=disk bytes=555 header=different-uuid creation=with-input", evidence.vulkan["Vulkan pipeline cache"])
    assertTrue(evidence.vulkan.getValue("Vulkan prebuild").contains("cache_only=0 full_build_attempts=8"))
    assertTrue(evidence.vulkan.values.none { "/data/" in it })
  }

  @Test fun exportsOnlyStructuredDvdEvidenceFromTheLatestBoot() {
    val log = """
      12-02 10:00:00.001 23 24 I hakuX-native-io: mvc2-dvd-v1 boot title=43430007 version=2 region=00000001
      12-02 10:00:00.002 23 24 I hakuX-native-io: mvc2-dvd-v1 open path=Media/Sounds lookup_status=c0000103
      12-02 10:01:00.001 25 26 I hakuX-native-io: mvc2-dvd-v1 boot title=43430007 version=2 region=00000001
      12-02 10:01:00.002 25 26 I hakuX-native-io: mvc2-dvd-v1 attributes path=Media/Sounds raw=20 effective=10
      12-02 10:01:00.003 25 26 I hakuX-native-io: mvc2-dvd-v1 open path=/data/user/0/private/file.iso
    """.trimIndent()
    val evidence = ProblemReport.readEvidence(log.reader().buffered())
    assertEquals(2, evidence.mvc2Dvd.size)
    assertTrue(evidence.mvc2Dvd.first().startsWith("12-02 10:01:00.001"))
    assertTrue(evidence.mvc2Dvd.last().endsWith("raw=20 effective=10"))
    assertTrue(evidence.errors.isEmpty())
  }
}
