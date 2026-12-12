package com.rfandango.haku_x.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalFoundationApi::class)
class LibraryCardBringIntoViewTest {
  private val spec = LibraryCardBringIntoView(1.05f)

  @Test fun visibleRowDoesNotRecenter() {
    assertEquals(0f, spec.calculateScrollDistance(240f, 160f, 450f), .001f)
  }

  @Test fun clippedRowsMoveOnlyFarEnoughToShowTheFocusOutline() {
    assertEquals(14f, spec.calculateScrollDistance(300f, 160f, 450f), .001f)
    assertEquals(-10f, spec.calculateScrollDistance(-6f, 160f, 450f), .001f)
  }

  @Test fun oversizedRowAlreadyCoveringTheViewportDoesNotOscillate() {
    assertEquals(0f, spec.calculateScrollDistance(-20f, 500f, 450f), .001f)
  }
}
