package com.rfandango.haku_x.data

/** Only an observed menu command can authorize permanent hiding. */
internal object MenuPolicy {
  const val SELECT_START = 108 // KEYCODE_BUTTON_START with the existing Select modifier
  val seconds = listOf(3, 5, 10, 15)
  val fields = listOf(ExperienceSetting.MENU_MODE, ExperienceSetting.MENU_TIMEOUT,
    ExperienceSetting.MENU_SIZE, ExperienceSetting.MENU_OPACITY, ExperienceSetting.MENU_GESTURE)

  enum class Mode { AUTO, ALWAYS, TIMED, HIDDEN }
  enum class Display { VISIBLE, TIMED, HIDDEN }

  fun defaultShortcut(used: Collection<Int>): Int =
    if (SELECT_START in used || -SELECT_START in used || -HotkeyGate.MODIFIER in used) 0 else SELECT_START

  fun display(mode: Mode, external: Boolean, verified: Boolean, verifiedBuiltIn: Boolean): Display =
    when (mode) {
      Mode.ALWAYS -> Display.VISIBLE
      Mode.TIMED -> Display.TIMED
      Mode.HIDDEN -> if (verified) Display.HIDDEN else Display.VISIBLE
      Mode.AUTO -> when {
        verifiedBuiltIn && verified -> Display.HIDDEN
        external -> Display.TIMED
        else -> Display.VISIBLE
      }
    }

  // The Android input bridge can mark the built-in controller as USB or Bluetooth.
  // Match a measured device pair, never a generic Xbox name or vendor alone.
  fun bridgedPad(model: String, hasHandheldTouch: Boolean, vendor: Int, product: Int, descriptor: String): Boolean {
    val host = model.lowercase().filter { it.isLetterOrDigit() }.removePrefix("anbernic")
    return when {
      vendor == 0x484b && product == 0x1101 && descriptor == "d8052cf2428534aa88de31302e28be1a28795d70" ->
        host == "rgrotate"
      vendor == 0x045e && product == 0x02fd && descriptor == "01a85ba7044c3d3c96030d501b88787e6aeb7b9a" ->
        host == "rg476h" || (host == "gammaosfull" && hasHandheldTouch)
      else -> false
    }
  }

  fun matches(device: String?, saved: String?, player: Int?): Boolean =
    device != null && device == saved && (player == null || player == 0)
}
