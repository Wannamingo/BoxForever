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

  @Test fun drumPrioritizesTitleInShortOrNarrowWindows() {
    assertTrue(drumLayout(320f, 520f, 1f).stacked)
    assertTrue(drumLayout(360f, 360f, 1f).stacked)
    val short = drumLayout(440f, 200f, 1f)
    assertFalse(short.stacked)
    assertTrue(short.wheelShare > .5f)
    assertFalse(drumLayout(850f, 500f, 1f).stacked)
    assertTrue(drumLayout(850f, 500f, 1f).wheelShare < .5f)
    assertTrue(drumLayout(500f, 460f, 1.4f).stacked)
  }
}
