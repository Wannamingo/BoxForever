package com.rfandango.haku_x.data

import com.rfandango.haku_x.TemperaturePolicy
import org.junit.Assert.*
import org.junit.Test

class HudOptionsTest {
  @Test fun invalidAppearanceCannotCreateAnInvisibleOrOversizedHud() {
    val options = HudOptions(textSize = Int.MAX_VALUE, background = -4).sanitized()
    assertEquals(18, options.textSize)
    assertEquals(0, options.background)
  }

  @Test fun individualSensorsCanBeHiddenWithoutInventingMissingReadings() {
    val readings = TemperaturePolicy.Readings(null, 45f, 42f, 31f)
    assertEquals("", readings.hudText(false, false, false))
    assertEquals("BAT 31°C", readings.hudText(false, false, true))
    assertEquals("SOC 42°C", readings.hudText(true, false, false))
    assertFalse(HudOptions(cpu = false, gpu = false, battery = false).temperatures)
  }

  @Test fun gameFpsCanBeTheOnlyEnabledMetric() {
    val fpsOnly = HudOptions(queuedFps = false, displayedFps = false, speed = false,
      cpu = false, gpu = false, battery = false, hitchMarker = false)
    assertTrue(fpsOnly.hasMetrics)
    assertFalse(fpsOnly.copy(guestFps = false).hasMetrics)
  }

  @Test fun speedAndFpsAreRatedAgainstTheirOwnTargets() {
    assertEquals(HudRating.GOOD, HudRating.speed(100f))
    assertEquals(HudRating.FAIR, HudRating.speed(90f))
    assertEquals(HudRating.POOR, HudRating.speed(80f))
    assertEquals(HudRating.POOR, HudRating.speed(125f))
    assertNull(HudRating.speed(null))

    assertEquals(HudRating.GOOD, HudRating.fps(30.0, 30))
    assertEquals(HudRating.FAIR, HudRating.fps(54.0, 60))
    assertEquals(HudRating.POOR, HudRating.fps(30.0, 60))
    assertNull(HudRating.fps(30.0, 0))
  }
}
