package com.rfandango.haku_x.ui.library

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLaunchTransitionTest {
  @Test fun centersAndEnlargesAGridCover() {
    val start = Rect(830f, 260f, 1100f, 665f)
    val viewport = Size(1280f, 960f)
    val target = centeredLaunchCover(viewport, start)

    assertEquals(viewport.width / 2f, target.center.x, .01f)
    assertEquals(viewport.height / 2f, target.center.y, .01f)
    assertEquals(start.width / start.height, target.width / target.height, .001f)
    assertTrue(target.width > start.width)
  }

  @Test fun fitsTheWholeCoverOnNarrowAndShallowScreens() {
    val start = Rect(0f, 0f, 400f, 600f)
    for (viewport in listOf(Size(360f, 800f), Size(854f, 320f))) {
      val target = centeredLaunchCover(viewport, start)
      assertTrue(target.left >= 0f && target.right <= viewport.width)
      assertTrue(target.top >= 0f && target.bottom <= viewport.height)
      assertEquals(2f / 3f, target.width / target.height, .001f)
    }
  }
}
