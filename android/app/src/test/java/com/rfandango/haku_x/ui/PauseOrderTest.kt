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
}
