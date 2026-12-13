package com.rfandango.haku_x.ui.library

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.rfandango.haku_x.data.LibraryView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryMotionTest {
  @Test fun oldGridPreferencesStillUsePulse() {
    assertEquals(LibraryView.COVERS, LibraryView.entries.single { it.id == "covers" })
    assertTrue(LibraryView.COVERS.isCoverGrid)
    assertTrue(LibraryView.SHOWCASE.isCoverGrid)
    assertFalse(LibraryView.LIST.isCoverGrid)
    assertEquals(LibraryView.entries.size, LibraryView.entries.map { it.id }.distinct().size)
  }

  @Test fun moveOneRowAndReverseFromPartialScroll() {
    // Two rows 180 high, 10 between them and 16 padding at the bottom.
    assertEquals(0f, libraryRowDistance(190, 180, 386, 16), .001f)
    assertEquals(190f, libraryRowDistance(380, 180, 386, 16), .001f)
    assertEquals(92f, libraryRowDistance(282, 180, 386, 16), .001f)
    assertEquals(-98f, libraryRowDistance(-98, 180, 386, 16), .001f)
  }

  @Test fun letterboxInsetsAreExcludedWithoutCropping() {
    val cell = Rect(10f, 20f, 210f, 320f)
    assertEquals(Rect(10f, 70f, 210f, 270f), fitLibraryArtwork(cell, 1f))
    assertEquals(Rect(35f, 20f, 185f, 320f), fitLibraryArtwork(cell, .5f))
  }

  @Test fun launchStartsAtSelectionAndSettlesAtTheSameCenterInBothWindows() {
    val viewport = Size(1280f, 960f)
    val origin = Rect(650f, 490f, 900f, 865f)
    val center = centeredLaunchCover(viewport, origin)
    assertEquals(origin, libraryFlight(viewport, origin, 0L))
    val peak = libraryFlight(viewport, origin, 267L)
    assertEquals(center.width * 1.024f, peak.width, .01f)
    assertEquals(center.center.x, peak.center.x, .01f)
    assertEquals(center.width, libraryFlight(viewport, origin, 440L).width, .01f)
    assertEquals(center.width, libraryFlight(viewport, origin, 5000L).width, .01f)
  }
}
