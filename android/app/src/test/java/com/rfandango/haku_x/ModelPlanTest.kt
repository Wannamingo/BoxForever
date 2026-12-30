package com.rfandango.haku_x

import com.rfandango.haku_x.ModelPlan.Action
import com.rfandango.haku_x.data.ExperienceOptions
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.PlayControls
import org.junit.Assert.*
import org.junit.Test

class ModelPlanTest {
  @Test fun englishNeedsOnlyRussian() {
    val plan = ModelPlan("en")
    assertEquals(listOf("ru"),plan.missing(emptySet()))
    assertEquals(Action.Ready,plan.decide(setOf("ru"),false,emptySet()))
  }

  @Test fun noDownloadsWithoutConsent() {
    for (source in PlayControls.languages) {
      assertEquals(Action.Confirm,ModelPlan(source).decide(emptySet(),false,emptySet()))
    }
  }

  @Test fun nonEnglishRequiresBothModels() {
    val plan = ModelPlan("ja")
    assertEquals(Action.Download("ru"),plan.decide(emptySet(),true,emptySet()))
    assertEquals(Action.Download("ja"),plan.decide(setOf("ru"),true,setOf("ru")))
    assertEquals(Action.Download("ru"),plan.decide(setOf("ja"),true,emptySet()))
    assertEquals(Action.Ready,plan.decide(setOf("ru","ja"),false,emptySet()))
  }

  @Test fun transferCallbackWithoutInstalledModelStopsUntilRetry() {
    val plan = ModelPlan("en")
    assertEquals(Action.Incomplete,plan.decide(emptySet(),true,setOf("ru")))
    assertEquals(Action.Download("ru"),plan.decide(emptySet(),true,emptySet()))
    assertEquals(Action.Ready,plan.decide(setOf("ru"),true,setOf("ru")))
  }

  @Test fun allFiveIntervalsAndLegacyDefaults() {
    val key = ExperienceSetting.SUBTITLE_INTERVAL
    assertEquals(listOf(500L,700L,1000L,1500L,2000L),PlayControls.subtitleIntervals)
    assertEquals(700L,PlayControls.subtitleIntervals[ExperienceOptions()[key]])
    for (index in PlayControls.subtitleIntervals.indices) {
      assertTrue(key.accepts(index))
      assertEquals(index,ExperienceOptions(mapOf(key to index))[key])
    }
    for (index in listOf(-1,5,700)) {
      assertFalse(key.accepts(index))
      assertEquals(1,key.sanitize(index))
    }
  }

  @Test fun slowOcrNeverSpinsAndFastOcrKeepsCadence() {
    assertEquals(150L,PlayControls.nextScanDelay(500L,1400L))
    assertEquals(600L,PlayControls.nextScanDelay(700L,100L))
    assertEquals(1900L,PlayControls.nextScanDelay(2000L,100L))
  }
}
