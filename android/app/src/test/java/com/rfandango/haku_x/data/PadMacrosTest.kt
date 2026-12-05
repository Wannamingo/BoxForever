package com.rfandango.haku_x.data

import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PadMacrosTest {
  private val shoulder = Binding.Key(KeyEvent.KEYCODE_BUTTON_R1)
  private val faceX = Binding.Key(KeyEvent.KEYCODE_BUTTON_X)
  private val faceY = Binding.Key(KeyEvent.KEYCODE_BUTTON_Y)
  private val chord = setOf(XInput.X, XInput.Y)

  @Test fun assignedButtonPublishesTheEntireChordAndLeavesOtherHeldInputsDown() {
    val profile = PadProfile(
      bind = mapOf(XInput.BLACK to listOf(shoulder), XInput.X to listOf(faceX), XInput.Y to listOf(faceY)),
      macros = mapOf(shoulder to chord),
    )
    val state = PadState()
    state.keys.addAll(listOf(shoulder.code, faceX.code))
    val pressed = state.compute(profile)
    assertEquals(0xFFFF0000L, pressed.packedAnalog())
    assertFalse(pressed.active(XInput.BLACK))
    state.keys.remove(shoulder.code)
    val heldSeparately = state.compute(profile, pressed)
    assertTrue(heldSeparately.active(XInput.X))
    assertFalse(heldSeparately.active(XInput.Y))
    state.keys.add(shoulder.code)
    val restoredMapping = state.compute(profile.copy(macros = emptyMap()))
    assertTrue(restoredMapping.active(XInput.BLACK))
    assertFalse(restoredMapping.active(XInput.Y))
  }

  @Test fun multipleMacrosMergeAndFocusLossReleasesOnlyTheirSources() {
    val otherShoulder = Binding.Key(KeyEvent.KEYCODE_BUTTON_L1)
    val profile = PadProfile(mapOf(XInput.X to listOf(faceX)), macros = mapOf(
      shoulder to chord, otherShoulder to setOf(XInput.Y, XInput.START),
    ))
    val state = PadState().apply { keys.addAll(listOf(shoulder.code, otherShoulder.code, faceX.code)) }
    val both = state.compute(profile)
    assertTrue(both.active(XInput.Y))
    assertTrue(both.active(XInput.START))
    state.keys.remove(shoulder.code)
    assertTrue(state.compute(profile).active(XInput.Y))
    assertTrue(state.releaseMacros(profile))
    assertFalse(state.releaseMacros(profile))
    val regular = state.compute(profile)
    assertTrue(regular.active(XInput.X))
    assertFalse(regular.active(XInput.Y))
    assertFalse(regular.active(XInput.START))
  }

  @Test fun assignedHalfOfAnAxisRespectsTheThresholdAndLoupe() {
    val axis = MotionEvent.AXIS_X
    val profile = PadProfile(mapOf(XInput.LS_X to listOf(Binding.Axis(axis, 1))),
      threshold = .6f, macros = mapOf(Binding.Axis(axis, -1) to chord))
    val state = PadState()
    state.axes[axis] = -.55f
    assertFalse(state.compute(profile).active(XInput.X))
    assertEquals(0, state.compute(profile).lx)
    state.axes[axis] = -.8f
    assertTrue(state.compute(profile).active(XInput.Y))
    assertFalse(state.compute(profile, suppressLeftStick = true).active(XInput.Y))
    assertTrue(state.releaseMacros(profile))
    assertFalse(state.compute(profile).active(XInput.X))
    state.axes[axis] = .8f
    assertTrue(state.compute(profile).lx > 0)
    assertFalse(state.compute(profile).active(XInput.Y))
  }

  @Test fun savedProfilesRoundTripMacrosAndStillLoadLegacyMappings() {
    val profile = Controllers.defaults(null).copy(macros = mapOf(shoulder to chord))
    assertEquals(profile, PadProfile.fromJson(profile.toJson()))
    val invalid = JSONObject("""{"bind":{"A":["k96"]},"macros":{"k103":["X","X"],"k104":["Y","LS_Y"]}}""")
    val old = PadProfile.fromJson(invalid)
    assertTrue(old.macros.isEmpty())
    assertTrue(old.bindsKey(96))
    assertTrue(profile.bindsKey(shoulder.code))
  }
}
