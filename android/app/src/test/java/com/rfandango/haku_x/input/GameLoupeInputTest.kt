package com.rfandango.haku_x.input

import com.rfandango.haku_x.data.Binding
import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.data.HotkeyGate
import com.rfandango.haku_x.data.PadOut
import com.rfandango.haku_x.data.PadProfile
import com.rfandango.haku_x.data.PadState
import com.rfandango.haku_x.data.XInput
import org.junit.Assert.*
import org.junit.Test

class GameLoupeInputTest {
  private val bindings = mapOf(HotkeyAction.LOUPE to 107)

  @Test fun loupeStartsOnPressAndStopsOnEitherRelease() {
    for (firstRelease in listOf(HotkeyGate.MODIFIER, 107)) {
      val gate = HotkeyGate()
      assertTrue(gate.event(HotkeyGate.MODIFIER, true, false, bindings).consume)
      assertEquals(HotkeyGate.Result(true, held = mapOf(HotkeyAction.LOUPE to true)), gate.event(107, true, false, bindings))
      assertEquals(HotkeyGate.Result(true), gate.event(107, true, true, bindings))
      assertEquals(HotkeyGate.Result(true, held = mapOf(HotkeyAction.LOUPE to false)), gate.event(firstRelease, false, false, bindings))
      val secondRelease = if (firstRelease == 107) HotkeyGate.MODIFIER else 107
      if (secondRelease == 107) assertTrue(gate.event(107, true, true, bindings).consume)
      assertEquals(HotkeyGate.Result(true), gate.event(secondRelease, false, false, bindings))
    }
  }

  @Test fun aStickAlreadyClickedBeforeSelectIsNotCapturedOnRepeat() {
    val gate = HotkeyGate()
    assertFalse(gate.event(107, true, false, bindings).consume)
    assertTrue(gate.event(HotkeyGate.MODIFIER, true, false, bindings).consume)
    assertEquals(HotkeyGate.Result(false, flushModifier = true), gate.event(107, true, true, bindings))
    assertFalse(gate.event(107, false, false, bindings).consume)
  }

  @Test fun releaseWaitsForNeutralAndDoesNotBlockOtherControllers() {
    val capture = LoupeStickCapture()
    assertTrue(capture.capture(1))
    assertFalse(capture.capture(2))
    assertTrue(capture.blocks(1, 0, 0))
    assertFalse(capture.blocks(2, 0, 9000))
    capture.release(1)
    assertTrue(capture.blocks(1, 0, 9000))
    assertTrue(capture.capture(2))
    assertFalse(capture.blocks(1, 0, 0))
    assertFalse(capture.blocks(1, 0, 9000))
    capture.retain(setOf(1))
    assertTrue(capture.capture(1))
  }

  @Test fun capturedPhysicalAxisCannotReachGuestThroughAnotherBinding() {
    val profile = PadProfile(mapOf(
      XInput.LS_X to listOf(Binding.Axis(0, 1)),
      XInput.RS_X to listOf(Binding.Axis(0, -1)),
      XInput.DPAD_LEFT to listOf(Binding.Axis(0, -1)),
      XInput.START to listOf(Binding.Key(108)),
    ))
    val input = PadState().apply { axes[0] = -1f; keys += 108 }
    val original = input.compute(profile)
    assertTrue(original.lx < 0 && original.rx > 0)
    assertTrue(original.buttons and PadOut.DIGITAL.getValue(XInput.DPAD_LEFT) != 0)
    val captured = input.compute(profile, suppressLeftStick = true)
    assertEquals(0, captured.lx)
    assertEquals(0, captured.rx)
    assertEquals(PadOut.DIGITAL.getValue(XInput.START), captured.buttons)
  }
}
