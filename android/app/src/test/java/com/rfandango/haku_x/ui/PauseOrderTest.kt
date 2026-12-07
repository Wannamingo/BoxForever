package com.rfandango.haku_x.ui

import com.rfandango.haku_x.ui.PauseActionId.*
import org.junit.Assert.assertEquals
import org.junit.Test

class PauseOrderTest {
  @Test fun defaultMatchesTheActionsAvailableToTheCurrentGame() {
    val current = listOf(EXIT, RESUME, SETTINGS, TOUCH_PROFILE, QUICK_SETTINGS)
    assertEquals(current, PauseOrder.arrange(current, emptyList()))
  }

  @Test fun keepsHiddenActionsAtTheirPositionsAfterEditingAnotherGame() {
    val saved = listOf(EXIT, CHEATS, RESUME, SAVE)
    val next = PauseOrder.remember(listOf(RESUME, SAVE, EXIT), saved)
    assertEquals(listOf(RESUME, CHEATS, SAVE, EXIT), PauseOrder.arrange(saved, next))
  }

  @Test fun ignoresUnknownAndDuplicateIdsAndShowsNewCommands() {
    val restored = PauseOrder.read("RESUME,REMOVED,EXIT,RESUME")
    assertEquals("RESUME,EXIT", PauseOrder.write(restored))
    assertEquals(listOf(RESUME, EXIT, REPORT), PauseOrder.arrange(listOf(EXIT, RESUME, REPORT), restored))
  }

  @Test fun changeOrderFollowsExistingCommandsUntilMoved() {
    val visible = listOf(EXIT, RESUME, REPORT, REORDER)
    val previous = PauseOrder.read("REPORT,RESUME,EXIT")
    assertEquals(listOf(REPORT, RESUME, EXIT, REORDER), PauseOrder.arrange(visible, previous))

    val moved = listOf(REPORT, RESUME, REORDER, EXIT)
    val saved = PauseOrder.write(PauseOrder.remember(moved, previous))
    assertEquals(moved, PauseOrder.arrange(visible, PauseOrder.read(saved)))
  }

  @Test fun remembersShownAndHiddenOverridesByActionId() {
    val restored = PauseOrder.readVisibility("-REPORT,+HUD,UNKNOWN,+REMOVED,-SLANG")
    assertEquals(mapOf(REPORT to false, HUD to true, SLANG to false), restored)
    assertEquals(restored, PauseOrder.readVisibility(PauseOrder.writeVisibility(restored)))
  }
}
