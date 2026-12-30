package com.rfandango.haku_x.data
import org.junit.Assert.*
import org.junit.Test

class RendererCapabilitiesTest {
  @Test fun dynamicBoundsAndTargetRemainValidWithImportedOrInheritedSettings() {
    val o=ExperienceOptions(mapOf(ExperienceSetting.DYNAMIC to 1,ExperienceSetting.DYNAMIC_MIN to 2,
      ExperienceSetting.DYNAMIC_MAX to 1,ExperienceSetting.DYNAMIC_TARGET to 44))
    assertEquals("dynamic=2,2,60",o.dynamicArgument())
    assertFalse(ExperienceSetting.DYNAMIC_TARGET.accepts(44))
    assertTrue(ExperienceSetting.DYNAMIC_TARGET.accepts(120))
    assertEquals("dynamic=0",ExperienceOptions().dynamicArgument())
  }
  @Test fun extendedScalePreservesWireValuesAndFpsSteps() {
    assertEquals(listOf(4,6,8,10,12),RenderScale.dynamicChoices.map(RenderScale::dynamicSteps))
    for(rate in 30..120 step 5) {
      val args=ExperienceOptions(mapOf(ExperienceSetting.DYNAMIC to 1,ExperienceSetting.DYNAMIC_MIN to 4,
        ExperienceSetting.DYNAMIC_MAX to 5,ExperienceSetting.DYNAMIC_TARGET to rate))
      assertEquals("dynamic=2.5,3,$rate",args.dynamicArgument())
    }
  }
  @Test fun reserveAndShortcutArbitration() {
    assertEquals(80*StorageBudget.MB,StorageBudget.required(64*StorageBudget.MB))
    val short=ShoulderShortcuts.encode(3,false)
    val hold=ShoulderShortcuts.encode(3,true)
    assertFalse(ShoulderShortcuts.conflict(HotkeyAction.MENU,short,HotkeyAction.SCREENSHOT,hold))
    assertTrue(ShoulderShortcuts.conflict(HotkeyAction.EXIT_LIBRARY,short,HotkeyAction.MENU,hold))
    assertTrue(ShoulderShortcuts.conflict(HotkeyAction.REWIND_FORWARD,short,HotkeyAction.MENU,hold))
    val gate=ShoulderShortcutGate()
    val map=mapOf(HotkeyAction.MENU to short,HotkeyAction.SCREENSHOT to hold)
    assertEquals(HotkeyAction.SCREENSHOT,gate.update(intArrayOf(255,255),map,true).action)
    assertFalse(gate.update(intArrayOf(0,255),map,true).held)
  }
  @Test fun metricVersionsUseDistinctLengthsAndOriginalOffsets() {
    val old=LongArray(46).apply { this[0]=1;this[22]=1;this[29]=60000 }
    assertEquals(0L,PresentationMetrics.from(old)!!.guest!!.lowMilli)
    val next=old.copyOf(49).apply { this[0]=2;this[46]=42000 }
    assertEquals(42000L,PresentationMetrics.from(next)!!.guest!!.lowMilli)
    assertEquals(60000L,PresentationMetrics.from(next)!!.guest!!.fpsMilli)
    assertNull(PresentationMetrics.from(next.copyOf(46)))
  }
  @Test fun deviceLimitsRestrictChoices() {
    assertEquals(listOf(0),RendererCapabilities.bounded(1).anisotropyChoices)
    assertEquals(listOf(0,2,4),RendererCapabilities.bounded(4).anisotropyChoices)
    assertEquals(listOf(0,2,4,8,16),RendererCapabilities.bounded(16).anisotropyChoices)
    assertEquals(listOf(0),RendererCapabilities.bounded(-1).anisotropyChoices)
  }
  @Test fun fractionalScaleKeepsLegacyDynamicBounds() {
    val options = ExperienceOptions(mapOf(ExperienceSetting.DYNAMIC to 1, ExperienceSetting.DYNAMIC_MIN to 3,
      ExperienceSetting.DYNAMIC_MAX to 1))
    assertEquals("dynamic=1.5,1.5,60", options.dynamicArgument())
    assertEquals("2", RenderScale.format(RenderScale.parse("2")!!))
    assertEquals("2.5", RenderScale.format(RenderScale.parse("2.5")!!))
    assertEquals(15, RenderScale.choices.size)
    for (value in listOf("0.5", "0.75", "1.25", "2.25", "4")) {
      assertEquals(value, RenderScale.format(RenderScale.parse(value)!!))
    }
    assertNull(RenderScale.parse("0.25"))
    assertNull(RenderScale.parse("1.2"))
    assertNull(RenderScale.parse("4.5"))
  }
  @Test fun importingUnknownAnisotropyNeverEnablesAnInvalidValue() {
    assertFalse(ExperienceSetting.ANISOTROPY.accepts(3))
    assertFalse(ExperienceSetting.ANISOTROPY.accepts(Int.MAX_VALUE))
    assertTrue(ExperienceSetting.ANISOTROPY.accepts(8))
    assertTrue(ExperienceSetting.ANISOTROPY.accepts(16))
    assertEquals(0,ExperienceOptions(mapOf(ExperienceSetting.ANISOTROPY to 3))[ExperienceSetting.ANISOTROPY])
  }
}
