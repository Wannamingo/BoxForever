package com.rfandango.haku_x.overlay

import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.input.TouchButtonState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TouchMacrosTest {
  @Test fun chordPressAndReleaseEachPublishOneCompleteReport() {
    val reports = mutableListOf<Set<Button>>()
    val inputs = TouchButtonState(reports::add)
    val chord = setOf(Button.X, Button.Y)
    inputs.replace(ControlId.MACRO_1, chord)
    inputs.replace(ControlId.MACRO_1, emptySet())
    assertEquals(listOf(chord, emptySet<Button>()), reports)
  }

  @Test fun regularButtonsAndOverlappingChordsKeepTheirSharedButtonsHeld() {
    val reports = mutableListOf<Set<Button>>()
    val inputs = TouchButtonState(reports::add)
    inputs.replace(ControlId.X, setOf(Button.X))
    inputs.replace(ControlId.MACRO_1, setOf(Button.X, Button.Y))
    inputs.replace(ControlId.MACRO_2, setOf(Button.Y, Button.RIGHT_TRIGGER))
    inputs.replace(ControlId.MACRO_1, emptySet())
    inputs.replace(ControlId.X, emptySet())
    inputs.clear()
    inputs.clear()
    assertEquals(listOf(setOf(Button.X), setOf(Button.X, Button.Y),
      setOf(Button.X, Button.Y, Button.RIGHT_TRIGGER), setOf(Button.Y, Button.RIGHT_TRIGGER),
      emptySet<Button>()), reports)
  }

  @Test fun macrosRetainPlacementAndButtonsAcrossAScreenSizeChange() {
    for (profile in TouchControlProfile.entries) {
      val layout = OverlayStore.defaults(1600f, 900f, profile)
      val combo = OverlayStore.macroDefault(ControlId.MACRO_3, 1600f, 900f, profile)
      combo.macroButtons = setOf(Button.Y, Button.X)
      combo.visible = false
      layout.controls[combo.id] = combo
      val restored = OverlayStore.decode(OverlayStore.encode(layout, 1600f, 900f), 800f, 450f, profile)[combo.id]
      assertEquals("X+Y", TouchMacros.label(restored.macroButtons))
      assertEquals(combo.cx / 2f, restored.cx, .01f)
      assertEquals(combo.cy / 2f, restored.cy, .01f)
      assertEquals(combo.radius / 2f, restored.radius, .01f)
      assertEquals(combo.opacity, restored.opacity, .01f)
      assertFalse(restored.visible)
    }
  }

  @Test fun oldLayoutsAndInvalidMacroEntriesLoadWithoutAddingControls() {
    val standard = JSONObject("""{"version":2,"controls":{"X":{"x":0.2,"o":0.7}}}""")
    val controls = standard.getJSONObject("controls")
    controls.put("MACRO_1", JSONObject().put("buttons", JSONArray(listOf("X", "Y"))))
    val profile = TouchControlProfile.CLASSIC
    val old = OverlayStore.decode(standard, 1600f, 900f, profile)
    assertEquals(320f, old[ControlId.X].cx, .001f)
    assertFalse(ControlId.MACRO_1 in old.controls)
    standard.put("version", 3)
    controls.getJSONObject("MACRO_1").put("buttons", JSONArray(listOf("X", "X")))
    val malformed = OverlayStore.decode(standard, 1600f, 900f, profile)
    assertEquals(320f, malformed[ControlId.X].cx, .001f)
    assertFalse(ControlId.MACRO_1 in malformed.controls)
  }
}
