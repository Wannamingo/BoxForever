package com.rfandango.haku_x

import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.data.GyroscopeMode
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SessionComponentsTest {
  @Test fun onlyColdBootMaySyncTheDisk() {
    assertTrue(GameSession.syncBeforeBoot(false, false))
    assertFalse(GameSession.syncBeforeBoot(true, false))
    assertFalse(GameSession.syncBeforeBoot(false, true))
    assertFalse(GameSession.syncBeforeBoot(true, true))
  }

  @Test fun missingRoomDirectoryDoesNotReenableMods() {
    assertFalse(RoomSession.allowsModManifest(true, null))
    assertFalse(RoomSession.allowsModManifest(false, File("stage")))
    assertTrue(RoomSession.allowsModManifest(false, null))
  }

  @Test fun parentDismissalDoesNotResumeUnderQuickSettings() {
    var paused = false
    lateinit var dialogs: PauseDialogs
    dialogs = PauseDialogs { paused = dialogs.count > 0 }
    val parent = dialogs.open {}
    val child = dialogs.open {}
    parent()
    parent()
    assertTrue(paused)
    assertEquals(1, dialogs.count)
    child()
    assertFalse(paused)
  }

  @Test fun failingCleanupReleasesPauseExactlyOnce() {
    val dialogs = PauseDialogs {}
    val close = dialogs.open { error("cleanup") }
    assertTrue(runCatching { close() }.isFailure)
    close()
    assertEquals(0, dialogs.count)
  }

  @Test fun debugCommandsNeverUseTheQuickOrAutoSlots() {
    assertEquals(SlotRequest(true, 1), SlotRequest.parse("save:1"))
    assertEquals(SlotRequest(false, 10), SlotRequest.parse("load:10"))
    for (bad in listOf("save:0", "save:11", "load:12", "delete:1", "save:1:2", "load:"))
      assertNull(SlotRequest.parse(bad))
  }

  @Test fun overlayClearsReleasedButtonsAndOpposingDirections() {
    var sample = emptyList<Number>()
    val bridge = InputRouter.OverlayBridge { buttons, analog, _, ly, _, _, lt, rt ->
      sample = listOf<Number>(buttons, analog, ly, lt, rt)
    }
    bridge.onButtonsChanged(setOf(Button.START, Button.A, Button.LEFT_TRIGGER, Button.LEFT_STICK_UP))
    assertEquals(listOf<Number>(16, 1, -1f, 1f, 0f), sample)
    bridge.onButtonsChanged(setOf(Button.LEFT_STICK_UP, Button.LEFT_STICK_DOWN))
    assertEquals(listOf<Number>(0, 0, 0f, 0f, 0f), sample)
  }

  @Test fun touchStickTakesPriorityOverGyroUntilCentered() {
    var right = 0f
    val bridge = InputRouter.OverlayBridge { _, _, _, _, rx, _, _, _ -> right = rx }
    bridge.setGyroscope(GyroscopeMode.AIMING, 0.6f, 0f)
    assertEquals(0.6f, right, 0f)
    bridge.onStickMoved(OnScreenController.Stick.RIGHT, -0.5f, 0f)
    assertEquals(-0.5f, right, 0f)
    bridge.onStickMoved(OnScreenController.Stick.RIGHT, 0f, 0f)
    assertEquals(0.6f, right, 0f)
  }
}
