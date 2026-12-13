package com.rfandango.haku_x.ui.library

import org.junit.Assert.*
import org.junit.Test

class LibraryLayoutTest {
  @Test fun listRespondsToWindowAndFontSize() {
    assertEquals(1, compactLayout(360f, 520f, 1f).columns)
    assertEquals(2, compactLayout(640f, 410f, 1f).columns)
    assertEquals(1, compactLayout(640f, 410f, 1.5f).columns)
    assertTrue(compactLayout(640f, 410f, 1.5f).rowHeight >= 64f)
    assertEquals(1, compactLayout(240f, 0f, 2f).rows)
  }

  @Test fun listReadsDownColumnsAndKeepsEveryGameOnAnOddFinalPage() {
    val layout = compactLayout(640f, 410f, 1f)
    assertEquals(8, layout.rows)
    val games = (0..20).toList()
    val order = layout.arrange(games)
    assertEquals(listOf(0, 8, 1, 9, 2, 10), order.take(6))
    assertEquals(listOf(16, 19, 17, 20, 18), order.takeLast(5))
    assertEquals(games, order.sorted())
    assertEquals(games, compactLayout(320f, 520f, 1f).arrange(games))
  }

  @Test fun squareWindowShowsCaptionAndNeighboursTogether() {
    val layout = drumLayout(480f, 380f, 1f)
    assertFalse(layout.stackedReel)
    assertTrue(layout.neighbours)
    assertEquals(.54f, layout.dialShare, .001f)
    assertEquals(.45f, layout.reelShare, .001f)
    assertEquals(98.8f, layout.captionHeight, .01f)
  }

  @Test fun reelRespondsToPortraitAndShortWindows() {
    assertTrue(drumLayout(320f, 520f, 1f).stackedReel)
    val narrow = drumLayout(360f, 265f, 1.4f)
    assertFalse(narrow.neighbours)
    assertTrue(narrow.dialShare > .54f)
    assertTrue(narrow.reelShare < .45f)
    assertFalse(drumLayout(480f, 195f, 1f).neighbours)
    assertTrue(drumLayout(850f, 510f, 1f).neighbours)
  }

  @Test fun reelProjectsSymmetricallyAboutTheFrontCover() {
    val front = reelPose(0f)
    assertEquals(0f, front.center, .001f)
    assertEquals(1f, front.scale, .001f)
    assertEquals(1f, front.alpha, .001f)
    for (offset in listOf(.25f, .5f, .8f, 1f)) {
      val up = reelPose(-offset)
      val down = reelPose(offset)
      assertEquals(-up.center, down.center, .001f)
      assertEquals(-up.angle, down.angle, .001f)
      assertEquals(up.scale, down.scale, .001f)
      assertTrue(down.center > 0 && down.scale < 1 && down.alpha < 1)
    }
    val neighbour = reelPose(1f)
    val angle = Math.toRadians(-neighbour.angle.toDouble())
    val half = neighbour.verticalScale / 2
    val nearEdge = neighbour.center - half * kotlin.math.cos(angle).toFloat() /
      (1f - half * kotlin.math.sin(angle).toFloat() / neighbour.camera)
    // The projected leading edge must clear the front cover and remain visible.
    assertTrue(nearEdge in 0.50f..0.56f)
    assertEquals(0f, reelPose(1.5f).alpha, .001f)
  }

  @Test fun arcNeverShowsTwoCopiesOfAShortListAtRest() {
    for (count in 3..6) {
      val visible = (-3..3).filter { arcOpacity(it.toFloat(), count) > 0f }
      assertEquals(visible.size, visible.map { Math.floorMod(it, count) }.distinct().size)
    }
    assertEquals(1f, arcOpacity(0f, 1), .001f)
    assertTrue(arcOpacity(2f, 5) > 0f)
  }
}
