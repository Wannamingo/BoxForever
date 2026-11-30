package com.rfandango.haku_x.ui.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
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
