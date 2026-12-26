package com.rfandango.haku_x.input

import android.view.KeyEvent.*
import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.data.KeyboardBindings
import com.rfandango.haku_x.data.VirtualPadButton
import org.junit.Assert.*
import org.junit.Test

class KeyboardBindingsTest {
  @Test fun legacyDefaultsAndUnassignedShortcuts() {
    val defaults = KeyboardPad.effectiveBindings(emptyMap())
    assertEquals(VirtualPadButton(KEYCODE_ENTER), defaults[KEYCODE_ENTER])
    assertEquals(VirtualPadButton(KEYCODE_ESCAPE), defaults[KEYCODE_ESCAPE])
    val save = KeyboardPad.shortcuts.entries.single { it.value == HotkeyAction.QUICK_SAVE }.key
    val load = KeyboardPad.shortcuts.entries.single { it.value == HotkeyAction.QUICK_LOAD }.key
    assertNull(defaults.getValue(save).binding)
    assertNull(defaults.getValue(load).binding)
    val existing = KeyboardBindings.decode("""{"66":{"binding":"k29","device":"keyboard"}}""")
    assertEquals(VirtualPadButton(KEYCODE_A, "keyboard"), existing?.get(KEYCODE_ENTER))
  }

  @Test fun gameBindingsOverrideConflictsAndUnbindingAndCanReturnToGlobal() {
    val save = KeyboardPad.shortcuts.entries.single { it.value == HotkeyAction.QUICK_SAVE }.key
    val global = mapOf(KEYCODE_U to VirtualPadButton(KEYCODE_F5), KEYCODE_ENTER to VirtualPadButton(KEYCODE_SPACE))
    val own = mapOf(save to VirtualPadButton(KEYCODE_F5), KEYCODE_ENTER to VirtualPadButton(null))
    val effective = KeyboardPad.effectiveBindings(global, own)
    assertEquals(VirtualPadButton(KEYCODE_F5), effective[save])
    assertNull(effective.getValue(KEYCODE_U).binding)
    assertNull(effective.getValue(KEYCODE_ENTER).binding)
    assertEquals(VirtualPadButton(KEYCODE_W), effective[KEYCODE_W])
    assertEquals(VirtualPadButton(KEYCODE_F5), KeyboardPad.effectiveBindings(global)[KEYCODE_U])
    assertEquals(own, KeyboardBindings.decode(KeyboardBindings.encode(own)))
  }
}
