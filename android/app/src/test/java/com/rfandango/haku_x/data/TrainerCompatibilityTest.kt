package com.rfandango.haku_x.data

import org.junit.Assert.*
import org.junit.Test

class TrainerCompatibilityTest {
  private val na = XboxTrainers.Release(0x12340001, 10, DiscInfo.REGION_NA)
  private val j = na.copy(regions = DiscInfo.REGION_JAPAN)
  private val eu = na.copy(regions = DiscInfo.REGION_REST_OF_WORLD)

  @Test fun explicitRegionsAndRegionSets() {
    assertTrue(TrainerCompatibility.matches(na, "Title (USA).etm", "Game"))
    assertFalse(TrainerCompatibility.matches(j, "Title (USA).etm", "Game"))
    assertTrue(TrainerCompatibility.matches(j, "Title (NTSC-J).etm", "Game"))
    assertFalse(TrainerCompatibility.matches(na, "Title (NTSC-J).etm", "Game"))
    assertTrue(TrainerCompatibility.matches(j, "Title (NTSC-PAL).etm", "Game"))
    assertTrue(TrainerCompatibility.matches(eu, "Title (NTSC-PAL).etm", "Game"))
    assertFalse(TrainerCompatibility.matches(eu, "Title [NTSC].etm", "Game"))
    assertTrue(TrainerCompatibility.matches(eu, "Title (global).etm", "Game"))
    assertTrue(TrainerCompatibility.matches(eu, "Title (v1.02).etm", "Game"))
  }

  @Test fun onlyExplicitXbeRevisionsAreEquatedWithTheCertificateVersion() {
    assertTrue(TrainerCompatibility.matches(na, "Title (v0.2).etm", "Game"))
    assertTrue(TrainerCompatibility.matches(na, "Title XBE revision 0x0A.etm", "Game"))
    assertFalse(TrainerCompatibility.matches(na, "Title XBE rev 8.etm", "Game"))
  }
}
