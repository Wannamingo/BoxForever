package com.rfandango.haku_x.data

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class ExperienceOptionsTest {
  @Test fun defaultsPreserveOutput() {
    val value = ExperienceOptions()
    assertEquals("audio=100,0,1,1", value.audioArgument())
    assertEquals("framing=0,0,0,0,100,0,0", value.framingArgument())
    assertFalse(value.enabled(ExperienceSetting.AUTO_SAVE))
    assertFalse(value.enabled(ExperienceSetting.THERMAL_WARNING))
    assertFalse(value.enabled(ExperienceSetting.AUTO_PERFORMANCE))
  }
  @Test fun automaticPolicyUsesTheDeviceDisplayWithinTheAppCeiling() {
    assertEquals(GraphicsOptions(1,false,"bilinear",120), AutomaticPerformance.choose(listOf(60f,120f,240f)))
    assertEquals(60,AutomaticPerformance.choose(listOf(59.94f)).fpsLimit)
    assertEquals(90,AutomaticPerformance.choose(listOf(60f,90f)).fpsLimit)
  }
  @Test fun automaticPolicyHasASafeFallbackForMissingDisplayData() {
    assertEquals(60,AutomaticPerformance.choose(emptyList()).fpsLimit)
    assertEquals(60,AutomaticPerformance.choose(listOf(Float.NaN,Float.POSITIVE_INFINITY)).fpsLimit)
  }
  @Test fun invalidValuesAreBounded() {
    val value = ExperienceOptions(mapOf(ExperienceSetting.VOLUME to -1, ExperienceSetting.ZOOM to Int.MAX_VALUE,
      ExperienceSetting.CROP_LEFT to 95, ExperienceSetting.SHIFT_X to -100))
    assertEquals(0, value[ExperienceSetting.VOLUME]); assertEquals(200, value[ExperienceSetting.ZOOM])
    assertEquals(15, value[ExperienceSetting.CROP_LEFT]); assertEquals(-20, value[ExperienceSetting.SHIFT_X])
  }
  @Test fun stickGainAndInversionPreserveDeadzone() {
    assertEquals(0f, StickTransform.apply(.1f, .2f, 2f, true), .0001f)
    assertEquals(-.5f, StickTransform.apply(.4f, .2f, 2f, true), .0001f)
    assertEquals(1f, StickTransform.apply(1f, .1f, 2f), .0001f)
    assertEquals(-1f, StickTransform.apply(-1f, .1f, 2f), .0001f)
  }
  @Test fun malformedStickValuesNeverReachNative() {
    assertEquals(0f, StickTransform.apply(Float.NaN, 0f), .0001f)
    assertTrue(StickTransform.apply(.5f, Float.POSITIVE_INFINITY, Float.NaN).isFinite())
  }
  @Test fun shortcutDoesNotSendSelectToGameAndTriggersOnRelease() {
    val gate = HotkeyGate(); val bindings = mapOf(HotkeyAction.MENU to 108)
    assertTrue(gate.event(109, true, false, bindings).consume)
    assertNull(gate.event(108, true, false, bindings).action)
    assertNull(gate.event(108, true, true, bindings).action)
    assertEquals(HotkeyAction.MENU, gate.event(108, false, false, bindings).action)
    val release = gate.event(109, false, false, bindings)
    assertTrue(release.consume); assertFalse(release.flushModifier)
  }
  @Test fun selectTapStillReachesGame() {
    val gate = HotkeyGate(); val bindings = mapOf(HotkeyAction.MENU to 108)
    gate.event(109, true, false, bindings)
    val result = gate.event(109, false, false, bindings)
    assertTrue(result.flushModifier); assertFalse(result.consume)
  }
  @Test fun selectTapOpensMenuOnPadsWithoutGuide() {
    val gate = HotkeyGate()
    val fallback = HotkeyAction.MENU
    val bindings = emptyMap<HotkeyAction, Int>()
    val select = HotkeyGate.MODIFIER
    assertTrue(gate.event(select, true, false, bindings, fallback).consume)
    assertNull(gate.event(select, true, true, bindings, fallback).action)
    val result = gate.event(select, false, false, bindings, fallback)
    assertEquals(fallback, result.action)
    assertTrue(result.consume)
    assertFalse(result.flushModifier)
  }
  @Test fun selectMenuFallbackKeepsChordsAndExplicitAssignments() {
    val gate = HotkeyGate()
    val fallback = HotkeyAction.MENU
    val select = HotkeyGate.MODIFIER
    val chord = mapOf(HotkeyAction.SCREENSHOT to KeyEvent.KEYCODE_BUTTON_X)
    gate.event(select, true, false, chord, fallback)
    gate.event(KeyEvent.KEYCODE_BUTTON_X, true, false, chord, fallback)
    assertEquals(HotkeyAction.SCREENSHOT, gate.event(KeyEvent.KEYCODE_BUTTON_X, false, false, chord, fallback).action)
    assertNull(gate.event(select, false, false, chord, fallback).action)
    val explicit = mapOf(HotkeyAction.SCREENSHOT to -select)
    gate.event(select, true, false, explicit, fallback)
    assertEquals(HotkeyAction.SCREENSHOT, gate.event(select, false, false, explicit, fallback).action)
  }
  @Test fun unboundChordFlushesSelectBeforeButton() {
    val gate = HotkeyGate(); val bindings = mapOf(HotkeyAction.MENU to 108)
    gate.event(109, true, false, bindings)
    val button = gate.event(96, true, false, bindings)
    assertTrue(button.flushModifier); assertFalse(button.consume)
    assertFalse(gate.event(109, false, false, bindings).consume)
  }
  @Test fun releasingModifierFirstStillFiresOnlyOnce() {
    val gate = HotkeyGate(); val bindings = mapOf(HotkeyAction.SCREENSHOT to 100)
    gate.event(109, true, false, bindings); gate.event(100, true, false, bindings)
    assertTrue(gate.event(109, false, false, bindings).consume)
    assertEquals(HotkeyAction.SCREENSHOT, gate.event(100, false, false, bindings).action)
    assertNull(gate.event(100, false, false, bindings).action)
  }
  @Test fun rewindHoldStopsOnEitherChordKeyAndDirectDoesNotNeedSelect() {
    val forward = HotkeyAction.REWIND_FORWARD
    for (release in listOf(HotkeyGate.MODIFIER, 103)) {
      val gate = HotkeyGate()
      val bindings = mapOf(forward to 103)
      gate.event(HotkeyGate.MODIFIER, true, false, bindings)
      assertEquals(mapOf(forward to true), gate.event(103, true, false, bindings).held)
      assertTrue(gate.event(103, true, true, bindings).held.isEmpty())
      assertEquals(mapOf(forward to false), gate.event(release, false, false, bindings).held)
    }
    val gate = HotkeyGate()
    val direct = mapOf(forward to -103, HotkeyAction.REWIND_BACK to -102)
    assertEquals(mapOf(forward to true), gate.event(103, true, false, direct).held)
    gate.event(HotkeyGate.MODIFIER, true, false, direct)
    assertTrue(gate.event(HotkeyGate.MODIFIER, false, false, direct).held.isEmpty())
    assertEquals(mapOf(forward to false), gate.event(103, false, false, direct).held)
    gate.event(102, true, false, direct)
    assertEquals(HotkeyAction.REWIND_BACK, gate.event(102, false, false, direct).action)
    assertTrue(ExperienceStore.validHotkey(-103))
    assertFalse(ExperienceSetting.FAST_FORWARD_SPEED.accepts(175))
  }

  @Test fun extraButtonCanBeBoundToFastForwardAndConsumesBothEdges() {
    val forward = HotkeyAction.REWIND_FORWARD
    val code = KeyEvent.KEYCODE_BUTTON_15
    val bindings = mapOf(forward to -code)
    val gate = HotkeyGate()
    assertTrue(ExperienceStore.validHotkey(-code))
    assertFalse(ExperienceStore.validHotkey(code))
    assertEquals(mapOf(forward to true), gate.event(code, true, false, bindings).held)
    assertEquals(HotkeyGate.Result(true), gate.event(code, true, true, bindings))
    assertEquals(HotkeyGate.Result(true, held = mapOf(forward to false)), gate.event(code, false, false, bindings))
  }

  @Test fun extraButtonCanUseAFunctionKeyOrAnUnmappedGamepadScanCode() {
    val unknown = KeyEvent.KEYCODE_UNKNOWN
    val function = KeyEvent.KEYCODE_F12
    val scan = 704
    val raw = requireNotNull(ShortcutButton.eventCode(unknown, scan, gamepad = true))
    assertEquals(scan, ShortcutButton.scanCode(raw))
    assertTrue(ExperienceStore.validHotkey(-raw))
    assertNull(ShortcutButton.eventCode(unknown, scan, gamepad = false))
    assertEquals(function, ShortcutButton.eventCode(function, scan, gamepad = false))
    assertEquals(HotkeyGate.MODIFIER, ShortcutButton.eventCode(HotkeyGate.MODIFIER, scan, gamepad = true))
    assertEquals(KeyEvent.KEYCODE_BUTTON_A, ShortcutButton.eventCode(KeyEvent.KEYCODE_BUTTON_A, scan, gamepad = true))
    assertNull(ShortcutButton.eventCode(KeyEvent.KEYCODE_BACK, scan, gamepad = true))
  }

  @Test fun directShortcutConsumesBothEdgesAndChordWinsWhileSelectIsHeld() {
    val gate = HotkeyGate()
    val key = KeyEvent.KEYCODE_BUTTON_A
    val select = HotkeyGate.MODIFIER
    val bindings = mapOf(HotkeyAction.SCREENSHOT to -key, HotkeyAction.QUICK_SAVE to key,
      HotkeyAction.MENU to -select)
    assertTrue(ExperienceStore.validHotkey(-key))
    assertTrue(gate.event(key, true, false, bindings).consume)
    assertEquals(HotkeyGate.Result(true), gate.event(key, true, true, bindings))
    assertEquals(HotkeyGate.Result(true, HotkeyAction.SCREENSHOT), gate.event(key, false, false, bindings))
    gate.event(select, true, false, bindings)
    gate.event(key, true, false, bindings)
    assertEquals(HotkeyGate.Result(true, HotkeyAction.QUICK_SAVE), gate.event(key, false, false, bindings))
    assertEquals(HotkeyGate.Result(true), gate.event(select, false, false, bindings))
    gate.event(select, true, false, bindings)
    assertEquals(HotkeyGate.Result(true, HotkeyAction.MENU), gate.event(select, false, false, bindings))
  }

  @Test fun aSelectChordEndsAStandaloneSelectHold() {
    val select = HotkeyGate.MODIFIER
    val key = KeyEvent.KEYCODE_BUTTON_X
    val gate = HotkeyGate()
    val bindings = mapOf(HotkeyAction.REWIND_FORWARD to -select, HotkeyAction.QUICK_LOAD to key)
    assertEquals(mapOf(HotkeyAction.REWIND_FORWARD to true), gate.event(select, true, false, bindings).held)
    assertEquals(mapOf(HotkeyAction.REWIND_FORWARD to false), gate.event(key, true, false, bindings).held)
    assertEquals(HotkeyAction.QUICK_LOAD, gate.event(key, false, false, bindings).action)
    assertTrue(gate.event(select, false, false, bindings).held.isEmpty())
  }
}
