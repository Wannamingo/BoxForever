package com.rfandango.haku_x.ui.update

import com.rfandango.haku_x.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
  @Test fun release319ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_319_changes, releaseNotesFor(63))
    assertTrue(shouldShowReleaseNotes(63, 62, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(63, 63, updatedInPlace = true))
  }

  @Test fun release318ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_318_changes, releaseNotesFor(62))
    assertTrue(shouldShowReleaseNotes(62, 61, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(62, 62, updatedInPlace = true))
  }

  @Test fun release317ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_317_changes, releaseNotesFor(61))
    assertTrue(shouldShowReleaseNotes(61, 60, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(61, 61, updatedInPlace = true))
  }

  @Test fun release316ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_316_changes, releaseNotesFor(60))
    assertTrue(shouldShowReleaseNotes(60, 59, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(60, 60, updatedInPlace = true))
  }

  @Test fun release315ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_315_changes, releaseNotesFor(59))
    assertTrue(shouldShowReleaseNotes(59, 58, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(59, 59, updatedInPlace = true))
  }

  @Test fun release314ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_314_changes, releaseNotesFor(58))
    assertTrue(shouldShowReleaseNotes(58, 57, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(58, 58, updatedInPlace = true))
  }

  @Test fun release313ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_313_changes, releaseNotesFor(57))
    assertTrue(shouldShowReleaseNotes(57, 56, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(57, 57, updatedInPlace = true))
  }

  @Test fun release312ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_312_changes, releaseNotesFor(56))
    assertTrue(shouldShowReleaseNotes(56, 55, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(56, 56, updatedInPlace = true))
  }

  @Test fun release311ShowsItsOwnNotesAfterAnUpgrade() {
    assertEquals(R.array.release_311_changes, releaseNotesFor(55))
    assertTrue(shouldShowReleaseNotes(55, 54, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(55, 55, updatedInPlace = true))
  }

  @Test fun upgradeShowsNotesOnlyWhenTheVersionHasNotBeenSeen() {
    assertTrue(shouldShowReleaseNotes(52, 51, updatedInPlace = true))
    assertTrue(shouldShowReleaseNotes(52, 0, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(52, 52, updatedInPlace = true))
    assertFalse(shouldShowReleaseNotes(51, 52, updatedInPlace = true))
  }

  @Test fun freshInstallationDoesNotInterruptSetup() {
    assertFalse(shouldShowReleaseNotes(52, 0, updatedInPlace = false))
  }
}
