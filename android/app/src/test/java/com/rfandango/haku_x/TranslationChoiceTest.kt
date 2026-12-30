package com.rfandango.haku_x

import com.rfandango.haku_x.data.*
import com.rfandango.haku_x.ui.settings.captionChoices
import org.junit.Assert.*
import org.junit.Test

class TranslationChoiceTest {
  @Test fun previousProfilesKeepTheirMeaning() {
    val key = ExperienceSetting.TEXT_ENGINE
    assertEquals(TranslationProvider.OPUS, ExperienceOptions().translationProvider)
    for (provider in TranslationProvider.entries) {
      assertTrue(key.accepts(provider.id))
      assertEquals(provider, ExperienceOptions(mapOf(key to provider.id)).translationProvider)
    }
    assertEquals(TranslationProvider.SAVED, TranslationProvider.from(1))
    assertEquals(TranslationProvider.GOOGLE, TranslationProvider.from(2))
    assertFalse(key.accepts(3))
    assertEquals(TranslationProvider.OPUS, TranslationProvider.from(3))
    assertEquals(listOf(R.string.tr_engine_local,R.string.tr_engine_dictionary,R.string.tr_engine_google),captionChoices[key])
  }

  @Test fun corruptStoredValueNeverEnablesGoogle() {
    val key = ExperienceSetting.TEXT_ENGINE
    for (value in listOf(-1,3,Int.MAX_VALUE)) {
      assertEquals(TranslationProvider.OPUS,ExperienceOptions(mapOf(key to value)).translationProvider)
    }
  }

  @Test fun cachePartitionsPreserveExistingOpusEntries() {
    val key = "5553004C.2/en-ru"
    assertEquals("opus-qa5/$key",TranslationProvider.OPUS.cacheScope(key))
    assertEquals(TranslationProvider.OPUS.cacheScope(key),TranslationProvider.SAVED.cacheScope(key))
    assertNotEquals(TranslationProvider.GOOGLE.cacheScope(key),TranslationProvider.OPUS.cacheScope(key))
  }

  @Test fun googleUsesOnlyMissingLanguagesAndWaitsForConsent() {
    for (source in PlayControls.languages) for (target in OpusRoutes.targets) {
      val plan = ModelPlan(source,target)
      val needed = if (source == target) emptySet() else setOf(source,target) - "en"
      assertEquals(needed,plan.missing(emptySet()).toSet())
      assertEquals(ModelPlan.Action.Ready,plan.decide(needed,false,emptySet()))
      if (needed.isNotEmpty()) assertEquals(ModelPlan.Action.Confirm,plan.decide(emptySet(),false,emptySet()))
    }
  }

  @Test fun nonEnglishPairChecksBothModels() {
    val plan = ModelPlan("ja","pt")
    assertEquals(ModelPlan.Action.Download("pt"),plan.decide(setOf("ja"),true, emptySet()))
    assertEquals(ModelPlan.Action.Incomplete,plan.decide(setOf("pt"),true,setOf("ja")))
    assertEquals(ModelPlan.Action.Ready,plan.decide(setOf("ja","pt"),false,emptySet()))
  }

  @Test fun existingProfilesUseTwentyPercent() {
    val key = ExperienceSetting.GOOGLE_CREDIT
    assertEquals(20, ExperienceOptions()[key])
    assertEquals(51,creditAlpha(ExperienceOptions()[key]))
    assertEquals(3,creditAlpha(1))
    assertEquals(255,creditAlpha(100))
  }

  @Test fun everyIntegerPercentIsSelectableAndChangesOnlyCredit() {
    val key = ExperienceSetting.GOOGLE_CREDIT
    assertEquals(1,key.minimum)
    assertEquals(100,key.maximum)
    assertFalse(key.accepts(0))
    assertFalse(key.accepts(101))
    var previous = 0
    for (percent in 1..100) {
      assertTrue(key.accepts(percent))
      val options = ExperienceOptions(mapOf(key to percent))
      assertEquals(percent,options[key])
      assertEquals(88,options[ExperienceSetting.TEXT_ALPHA])
      assertTrue(creditAlpha(percent) > previous)
      previous = creditAlpha(percent)
    }
  }
}
