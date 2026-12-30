package com.rfandango.haku_x.data

import com.rfandango.haku_x.data.MenuPolicy.Display.*
import com.rfandango.haku_x.data.MenuPolicy.Mode
import org.junit.Assert.*
import org.junit.Test

class MenuPolicyTest {
  @Test fun internalBridgesDoNotCaptureOrdinaryBluetoothPads() {
    val gamma = "01a85ba7044c3d3c96030d501b88787e6aeb7b9a"
    val rotate = "d8052cf2428534aa88de31302e28be1a28795d70"
    assertTrue(MenuPolicy.bridgedPad("RG Rotate", true, 0x484b, 0x1101, rotate))
    assertTrue(MenuPolicy.bridgedPad("GammaOS Full", true, 0x045e, 0x02fd, gamma))
    assertTrue(MenuPolicy.bridgedPad("RG 476H", false, 0x045e, 0x02fd, gamma))
    assertFalse(MenuPolicy.bridgedPad("Phone", true, 0x045e, 0x02fd, gamma))
    assertFalse(MenuPolicy.bridgedPad("GammaOS Full", false, 0x045e, 0x02fd, gamma))
    assertFalse(MenuPolicy.bridgedPad("RG 476H", true, 0x045e, 0x02fd, "real Bluetooth device"))
    assertFalse(MenuPolicy.bridgedPad("RG Rotate", true, 0x045e, 0x02fd, gamma))
  }

  @Test fun touchAndBuiltInControllersNeedAWorkingCommand() {
    assertEquals(VISIBLE, MenuPolicy.display(Mode.AUTO, false, false, false))
    assertEquals(VISIBLE, MenuPolicy.display(Mode.AUTO, false, true, false))
    assertEquals(HIDDEN, MenuPolicy.display(Mode.AUTO, false, true, true))
    assertEquals(VISIBLE, MenuPolicy.display(Mode.AUTO, false, false, true))
  }

  @Test fun externalPadTimesOutAndDisconnectRestoresTouch() {
    assertEquals(TIMED, MenuPolicy.display(Mode.AUTO, true, false, false))
    assertEquals(TIMED, MenuPolicy.display(Mode.AUTO, true, true, false))
    assertEquals(VISIBLE, MenuPolicy.display(Mode.AUTO, false, false, false))
    assertEquals(VISIBLE, MenuPolicy.display(Mode.HIDDEN, true, false, false))
    assertEquals(HIDDEN, MenuPolicy.display(Mode.HIDDEN, true, true, false))
  }

  @Test fun explicitVisibilityAndTimeoutWin() {
    for (pad in listOf(true, false)) for (verified in listOf(true, false)) {
      assertEquals(VISIBLE, MenuPolicy.display(Mode.ALWAYS, pad, verified, verified))
      assertEquals(TIMED, MenuPolicy.display(Mode.TIMED, pad, verified, verified))
    }
  }

  @Test fun changedDeviceMappingAndSecondPlayerCannotAuthorizeHiding() {
    assertFalse(MenuPolicy.matches(null, null, null))
    assertFalse(MenuPolicy.matches("new", "old", 0))
    assertFalse(MenuPolicy.matches("pad", "pad", 1))
    assertTrue(MenuPolicy.matches("pad", "pad", 0))
    assertTrue(MenuPolicy.matches("keyboard", "keyboard", null))
  }

  @Test fun defaultNeverOverridesUserCommands() {
    for (key in listOf(108, -108, -109)) assertEquals(0, MenuPolicy.defaultShortcut(listOf(key, 107)))
    assertEquals(108, MenuPolicy.defaultShortcut(listOf(0, 107)))
  }

  @Test fun defaultAndLimits() {
    val initial = ExperienceOptions()
    assertEquals(Mode.AUTO.ordinal, initial[ExperienceSetting.MENU_MODE])
    assertEquals(listOf(3, 5, 10, 15), MenuPolicy.seconds)
    assertEquals(5, MenuPolicy.seconds[initial[ExperienceSetting.MENU_TIMEOUT]])
    assertEquals(50, ExperienceSetting.MENU_SIZE.sanitize(1))
    assertEquals(150, ExperienceSetting.MENU_SIZE.sanitize(500))
    assertEquals(10, ExperienceSetting.MENU_OPACITY.sanitize(0))
    assertEquals(100, ExperienceSetting.MENU_OPACITY.sanitize(101))
    assertFalse(initial.enabled(ExperienceSetting.MENU_GESTURE))
  }
}
