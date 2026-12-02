package com.rfandango.haku_x.data

import org.junit.Assert.*
import org.junit.Test

class LibraryOrganizationTest {
  @Test fun savedMembershipSurvivesReloadAndUsesTitleRevisionAsIdentity() {
    val disc = DiscInfo("Burnout 3", 0x4541005B, 2, 7, 0, null)
    val key = checkNotNull(LibraryOrganization.key(disc))
    val state = LibraryOrganization.State(setOf(key), listOf(LibraryOrganization.Collection("group", "Racing", setOf(key))))
    val restored = LibraryOrganization.decode(LibraryOrganization.encode(state))
    assertEquals(state, restored)
    assertTrue(LibraryOrganization.key(disc.copy(title = "different image", partition = 8)) in restored.favorites)
    assertFalse(LibraryOrganization.key(disc.copy(version = 1)) in restored.collections.single().titles)
    assertNull(LibraryOrganization.key(disc.copy(titleId = 0)))
  }

  @Test fun collectionNamesAreUniqueWithoutDependingOnCaseOrEditHistory() {
    val state = LibraryOrganization.State(collections = listOf(LibraryOrganization.Collection("id", "Racing")))
    assertFalse(state.nameAvailable(" racing "))
    assertTrue(state.nameAvailable(" racing ", "id"))
    assertFalse(state.nameAvailable("two\nlines"))
    assertTrue(state.nameAvailable("Rally"))
  }
}
