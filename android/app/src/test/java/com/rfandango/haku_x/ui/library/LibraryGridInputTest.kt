package com.rfandango.haku_x.ui.library

import org.junit.Assert.*
import org.junit.Test

class LibraryGridInputTest {
  @Test fun rapidTapsAreIndependentOfTheRepeatInterval() {
    val keys = GridKeySessions()
    var moves = 0
    repeat(10) {
      val t = 10L * it
      repeat(2) { assertTrue(keys.move(1, 20, t, t, false) { moves++; true }) }
      assertTrue(keys.up(1, 20, t, false))
    }
    assertEquals(10, moves)
  }

  @Test fun nativeRepeatsAreConsumedAtMostOncePerAnimation() {
    for (period in listOf(20L, 50L, 100L)) {
      val keys = GridKeySessions()
      val moves = mutableListOf<Long>()
      for (t in 0L..1000L step period) {
        assertTrue(keys.move(2, 20, 0, t, t > 0) { moves += t; true })
      }
      val stride = ((150 + period - 1) / period) * period
      assertEquals((0L..1000L step stride).toList(), moves)
      assertTrue(keys.up(2, 20, 0, false))
      assertFalse(keys.move(2, 20, 0, 1300, true) { error("repeat after release") })
    }
  }

  @Test fun lostUpDirectionReversalAndAnotherController() {
    val keys = GridKeySessions()
    var steps = 0
    fun down(device: Int, code: Int, time: Long, repeated: Boolean = false) =
      keys.move(device, code, time, time + 500, repeated) { steps++; true }
    down(1, 20, 10)
    down(1, 20, 80)
    keys.up(1, 20, 10, false)
    down(1, 19, 90)
    assertTrue(down(1, 20, 80, true))
    down(2, 19, 95)
    keys.clear(1)
    assertFalse(down(1, 19, 90, true))
    assertTrue(keys.move(2, 19, 95, 900, true) { steps++; true })
    assertEquals(5, steps)
    keys.stopRepeat()
    assertTrue(keys.move(2, 19, 95, 1300, true) { error("lost ownership") })
  }

  @Test fun confirmAndDetailsRequireOneMatchingPress() {
    val keys = GridKeySessions()
    val callbacks = mutableListOf<Boolean>()
    fun down(t: Long) = keys.action(1, 96, t, false) { { long -> callbacks.add(long) } }
    down(1)
    keys.up(1, 96, 1, true)
    down(2)
    keys.clear(1)
    assertFalse(keys.up(1, 96, 2, false))
    down(3)
    down(4)
    keys.up(1, 96, 3, false)
    keys.up(2, 96, 4, false)
    assertTrue(keys.action(1, 96, 4, true) { error("bound twice") })
    keys.up(1, 96, 4, false)
    down(5)
    keys.longPress(1, 96, 5)
    keys.up(1, 96, 5, false)
    assertEquals(listOf(false, true), callbacks)
  }

  @Test fun nextCommandUsesTheAcceptedCellBeforeTheScrollSettles() {
    fun move(from: GridCell, key: GridStep, size: Int = 20, rtl: Boolean = false) =
      gridDestination(from.index, size, 4, from.column, key, rtl)
    val from = GridCell(6, 2)
    val down = checkNotNull(move(from, GridStep.DOWN))
    assertEquals(GridCell(11, 3), move(down, GridStep.RIGHT))
    assertEquals(GridCell(9, 1), move(down, GridStep.RIGHT, rtl = true))
    assertEquals(from, move(down, GridStep.UP))
    val end = checkNotNull(move(GridCell(7, 3), GridStep.DOWN, 10))
    assertEquals(GridCell(9, 3), end)
    assertEquals(GridCell(7, 3), move(end, GridStep.UP, 10))
    assertNull(move(end, GridStep.RIGHT, 10))
    assertNull(move(GridCell(2, 2), GridStep.UP))
    assertNull(move(from, GridStep.RIGHT, 0))
  }

  @Test fun staleRestoreCannotCompleteEvenWhenTheTargetReturnsToTheSameUri() {
    val owner = GridEpoch()
    val first = owner.advance()
    val next = owner.advance()
    val last = owner.advance()
    assertFalse(owner.owns(first))
    assertFalse(owner.owns(next))
    assertTrue(owner.owns(last))
  }

  @Test fun stickRestorationPrefersVisibilityThenColumnThenCenterAndStableIndex() {
    data class Card(val index: Int, val col: Int, val y: Float, val full: Boolean)
    val old = Card(0, 2, 0f, false)
    val a = Card(1, 1, 40f, true)
    val b = Card(2, 1, 60f, true)
    val c = Card(3, 0, 50f, true)
    fun choose(vararg cards: Card) = restoreCandidate(cards.toList(), cards.firstOrNull { it.index == 0 },
      2, 50f, Card::full, Card::col, Card::y, Card::index)
    assertEquals(a, choose(old, c, b, a))
    assertEquals(old, choose(old, c.copy(full = false)))
    assertEquals(b, choose(old, c, b, a.copy(y = 10f)))
    assertEquals(0, choose(old.copy(full = true), b, a)?.index)
    assertNull(choose())
  }

  @Test fun listReflowKeepsTheSameIdentity() {
    val games = (0..20).toList()
    val wide = compactLayout(640f, 410f, 1f).arrange(games)
    assertEquals(listOf(0,8,1,9,2,10,3,11,4,12,5,13,6,14,7,15,16,19,17,20,18), wide)
    val selected = wide[7]
    assertEquals(11, compactLayout(360f, 410f, 1f).arrange(games).indexOf(selected))
  }
}
