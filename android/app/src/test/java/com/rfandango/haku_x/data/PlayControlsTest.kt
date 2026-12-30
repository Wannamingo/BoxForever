package com.rfandango.haku_x.data

import org.junit.Assert.*
import org.junit.Test

class PlayControlsTest {
  @Test fun defaultsAreNeutral() {
    val o = ExperienceOptions()
    assertEquals(0,PlayControls.flags(o))
    assertEquals(0,o[ExperienceSetting.INPUT_LATENCY])
    assertEquals(0,o[ExperienceSetting.GAIN])
    assertFalse(o.enabled(ExperienceSetting.SLOT_ADVANCE))
    assertEquals(12,ExperienceSetting.GAIN.sanitize(48))
    assertEquals(-12,ExperienceSetting.EQ_MID.sanitize(-16))
    assertEquals(PlayControls.languages.lastIndex,ExperienceSetting.OCR_SOURCE.maximum)
  }
  @Test fun profilesAreValid() {
    assertEquals(5,PlayControls.profiles.distinct().size)
    for (preset in PlayControls.profiles) {
      assertTrue(preset.all { (key,value) -> key.accepts(value) })
      assertTrue(ExperienceSetting.AUDIO_SYNC !in preset)
    }
    assertEquals(2,PlayControls.flags(ExperienceOptions(PlayControls.profiles.last())))
    assertEquals(15,PlayControls.flags(ExperienceOptions(mapOf(ExperienceSetting.MONO to 1,
      ExperienceSetting.NIGHT to 1,ExperienceSetting.BASS to 1,ExperienceSetting.AUDIO_SYNC to 1))))
  }
  @Test fun slotRingExcludesAuto() {
    assertEquals(10,PlayControls.nextSlot(11,-1,11))
    assertEquals(11,PlayControls.nextSlot(1,-1,11))
    assertEquals(1,PlayControls.nextSlot(11,1,11))
    assertEquals(1,PlayControls.nextSlot(11,1,10))
    assertEquals(1,PlayControls.nextSlot(10,1,10))
  }
  @Test fun dpadIsSuppressedOnlyInAssignedChord() {
    val rb=IntArray(8).apply { this[4]=255 }
    val none=IntArray(8)
    for ((action,code) in ShoulderShortcuts.slots) {
      assertTrue(ShoulderShortcuts.valid(code))
      val dir=ShoulderShortcuts.mask(code) ushr 8
      for (reverse in listOf(false,true)) {
        val gate=ShoulderShortcutGate()
        val first=gate.update(if(reverse) none else rb,ShoulderShortcuts.slots,true,if(reverse) dir else 0)
        assertNull(first.action)
        assertEquals(0,first.suppressed)
        val press=gate.update(rb,ShoulderShortcuts.slots,true,dir)
        assertEquals(action,press.action)
        assertEquals(ShoulderShortcuts.mask(code),press.suppressed)
        assertNull(gate.update(rb,ShoulderShortcuts.slots,true,dir).action)
        assertEquals(0,gate.update(none,ShoulderShortcuts.slots,true).suppressed)
      }
    }
  }
  @Test fun compareIsReleasedOnEitherEdge() {
    val keys=mapOf(HotkeyAction.FILTER_COMPARE to ShoulderShortcuts.pairs[0])
    val gate=ShoulderShortcutGate()
    val both=IntArray(8).apply { this[4]=255; this[5]=255 }
    assertTrue(gate.update(both,keys,true).held)
    both[4]=0
    val result=gate.update(both,keys,true)
    assertFalse(result.held)
    assertEquals(HotkeyAction.FILTER_COMPARE,result.action)
  }
}
