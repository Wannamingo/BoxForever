package com.rfandango.haku_x.data

import android.view.KeyEvent

internal object ShortcutButton {
  private const val SCAN_CODE_BASE = 1000
  const val MAX_CODE = SCAN_CODE_BASE + 0xffff

  fun scanCode(code: Int): Int? =
    code.takeIf { it in (SCAN_CODE_BASE + 1)..MAX_CODE }?.minus(SCAN_CODE_BASE)

  private fun extraKey(code: Int) = code in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 ||
    code in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12

  fun valid(code: Int) = extraKey(code) || scanCode(code) != null ||
    code in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
    code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT

  fun eventCode(keyCode: Int, scanCode: Int, gamepad: Boolean): Int? = when {
    extraKey(keyCode) -> keyCode
    gamepad && keyCode == KeyEvent.KEYCODE_UNKNOWN && scanCode in 1..0xffff -> SCAN_CODE_BASE + scanCode
    gamepad && valid(keyCode) && this.scanCode(keyCode) == null -> keyCode
    else -> null
  }

  fun eventCode(event: KeyEvent, gamepad: Boolean): Int? {
    // Some handhelds report their extra buttons through a separate input device.
    if (!gamepad && event.device?.isVirtual != false) return null
    return eventCode(event.keyCode, event.scanCode, gamepad)
  }
}
