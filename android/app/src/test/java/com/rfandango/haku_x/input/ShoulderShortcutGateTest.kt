package com.rfandango.haku_x.input

import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.data.ShoulderShortcutGate
import com.rfandango.haku_x.data.ShoulderShortcuts
import org.junit.Assert.*
import org.junit.Test

class ShoulderShortcutGateTest {
  @Test fun exitRequiresBothBumpersUntilReleaseOrFocusLoss() {
    for(release in listOf(4,5,-1)) {
      val gate=ShoulderShortcutGate()
      val pressure=IntArray(8).apply { this[4]=255;this[5]=255 }
      assertEquals(HotkeyAction.EXIT_LIBRARY,gate.update(pressure,bindings,true).action)
      assertNull(gate.update(pressure,bindings,true).action)
      if(release>=0) pressure[release]=0
      val end=gate.update(pressure,bindings,release>=0)
      assertFalse(end.held)
      assertEquals(HotkeyAction.EXIT_LIBRARY,end.action)
      assertNull(gate.update(pressure,bindings,true).action)
    }
  }

  @Test fun heldTripleCancelsOnFirstReleaseAndConflictsWithSubset() {
    val code=ShoulderShortcuts.encode(7,true)
    assertTrue(ShoulderShortcuts.valid(code))
    assertFalse(ShoulderShortcuts.valid(ShoulderShortcuts.encode(15,false)))
    assertTrue(ShoulderShortcuts.overlaps(code,ShoulderShortcuts.encode(3,false)))
    val gate=ShoulderShortcutGate()
    val p=intArrayOf(255,255,0,0,0,0,0,0)
    val map=mapOf(HotkeyAction.SCREENSHOT to code)
    assertNull(gate.update(p,map,true).action)
    p[2]=255
    assertTrue(gate.update(p,map,true).held)
    p[0]=0
    assertEquals(HotkeyAction.SCREENSHOT,gate.update(p,map,true).action)
  }

  @Test fun manualHudSurvivesPresetsAndColorsRespectLowerLimit() {
    val hud=com.rfandango.haku_x.data.HudOptions(speed=false,graph=true)
    val compact=hud.copy(preset=1).effective()
    assertTrue(compact.displayedFps)
    assertFalse(compact.speed || compact.temperatures || compact.graph || compact.queuedFps || compact.guestFps)
    assertTrue(hud.effective().graph)
    assertEquals(45,hud.colorTarget(45,60))
    assertEquals(30,hud.colorTarget(55,30))
    assertEquals(0,hud.colorTarget(120,0))
    assertEquals(60,hud.copy(automaticColor=false).colorTarget(45,60))
  }

  private val bindings = ShoulderShortcuts.suggested
  private val leftBumper = 5
  private val rightTrigger = 7

  @Test fun eitherPressOrderStartsFastForwardAndEitherReleaseStopsIt() {
    for ((first, second) in listOf(leftBumper to rightTrigger, rightTrigger to leftBumper)) {
      for (release in listOf(first, second)) {
        val gate = ShoulderShortcutGate()
        val pressure = IntArray(8)
        pressure[first] = 255
        assertEquals(ShoulderShortcutGate.Result(0), gate.update(pressure, bindings, true))
        pressure[second] = 255
        val started = gate.update(pressure, bindings, true)
        assertEquals(HotkeyAction.REWIND_FORWARD, started.action)
        assertTrue(started.held)
        assertEquals((1 shl first) or (1 shl second), started.suppressed)
        assertNull(gate.update(pressure, bindings, true).action)
        pressure[release] = 0
        val stopped = gate.update(pressure, bindings, true)
        assertEquals(HotkeyAction.REWIND_FORWARD, stopped.action)
        assertFalse(stopped.held)
        assertEquals(1 shl (if (release == first) second else first), stopped.suppressed)
      }
    }
  }

  @Test fun analogTriggersUseHysteresisAndDoNotRepeatTheMenuCommand() {
    val gate = ShoulderShortcutGate()
    val pressure = IntArray(8)
    pressure[6] = 152
    pressure[7] = 255
    assertNull(gate.update(pressure, bindings, true).action)
    pressure[6] = 153
    assertEquals(HotkeyAction.MENU, gate.update(pressure, bindings, true).action)
    pressure[6] = 110
    assertNull(gate.update(pressure, bindings, true).action)
    pressure[6] = 0
    assertNull(gate.update(pressure, bindings, true).action)
    pressure[6] = 153
    assertEquals(HotkeyAction.MENU, gate.update(pressure, bindings, true).action)
  }

  @Test fun leavingGameplayStopsHeldActionWithoutRestartingItOnReturn() {
    val gate = ShoulderShortcutGate()
    val pressure = IntArray(8).apply { this[leftBumper] = 255; this[rightTrigger] = 255 }
    assertTrue(gate.update(pressure, bindings, true).held)
    assertFalse(gate.update(pressure, bindings, false).held)
    assertNull(gate.update(pressure, bindings, true).action)
  }
}
