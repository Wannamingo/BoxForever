package com.rfandango.haku_x.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryGamepadTest {
  @Test fun physicalTriggerCountsOnceAcrossKeyAndAxis() {
    val trigger = LibraryTrigger()
    assertTrue(trigger.key(true))
    assertFalse(trigger.axis(.8f))
    assertFalse(trigger.key(true))
    assertFalse(trigger.key(false))
    assertFalse(trigger.axis(.5f))
    assertFalse(trigger.axis(0f))
    assertTrue(trigger.axis(.7f))
    assertFalse(trigger.key(true))
    assertFalse(trigger.axis(0f))
    assertFalse(trigger.key(false))
    assertTrue(trigger.key(true))
  }

  @Test fun jumpsUseFirstVisibleTitleInEachGroup() {
    val letters = LibraryLetters(listOf("1999", "Alpha", "another", "Бокс", "Буря", "Ёлки"))
    assertEquals("#" to 0, letters.step(null, 1))
    assertEquals("A" to 1, letters.step(0, 1))
    assertEquals("Б" to 3, letters.step(2, 1))
    assertEquals("Б" to 3, letters.step(5, -1))
    assertEquals("Ё" to 5, letters.step(null, -1))
    assertNull(letters.step(0, -1))
    assertNull(letters.step(5, 1))
    assertNull(LibraryLetters(emptyList()).step(null, 1))
  }
}
