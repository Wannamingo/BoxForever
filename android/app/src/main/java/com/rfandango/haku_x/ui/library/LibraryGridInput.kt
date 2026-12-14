package com.rfandango.haku_x.ui.library

/** Android synthesizes the hat/left stick D-pad. Do not start a second repeat timer.
 * Only an existing owned press may repeat, at most once per row animation.
 */
internal class GridKeySessions {
  private data class Press(val downTime: Long, var acceptedAt: Long, var release: ((Boolean) -> Unit)?)
  private val held = mutableMapOf<Pair<Int, Int>, Press>()
  private var repeating: Press? = null

  fun move(device: Int, code: Int, downTime: Long, time: Long, repeat: Boolean, step: () -> Boolean): Boolean {
    val key = device to code
    val previous = held[key]
    if (repeat) {
      if (previous == null || previous.downTime != downTime) return false
      if (repeating === previous && time - previous.acceptedAt >= 150L) {
        previous.acceptedAt = time
        if (!step()) repeating = null
      }
      return true
    }
    if (previous?.downTime == downTime) return true
    held.remove(key)
    repeating = null
    if (!step()) return false
    val press = Press(downTime, time, null)
    held[key] = press
    repeating = press
    return true
  }

  fun action(device: Int, code: Int, downTime: Long, repeat: Boolean, bind: () -> ((Boolean) -> Unit)?): Boolean {
    val key = device to code
    if (held[key]?.downTime == downTime) return true
    if (repeat) return false
    held.remove(key)
    val release = bind() ?: return false
    held[key] = Press(downTime, 0, release)
    return true
  }

  fun longPress(device: Int, code: Int, downTime: Long) {
    val press = held[device to code]?.takeIf { it.downTime == downTime } ?: return
    val release = press.release ?: return
    press.release = null
    release(true)
  }

  fun matches(device: Int, code: Int, downTime: Long) = held[device to code]?.downTime == downTime

  fun up(device: Int, code: Int, downTime: Long, canceled: Boolean): Boolean {
    val key = device to code
    val press = held[key] ?: return false
    if (press.downTime != downTime) return true // late UP from a superseded physical press
    held.remove(key)
    if (repeating === press) repeating = null
    if (!canceled) press.release?.invoke(false)
    return true
  }

  fun stopRepeat() { repeating = null }

  fun clear(device: Int? = null) {
    held.entries.removeAll { (key, press) ->
      val remove = device == null || key.first == device
      if (remove && repeating === press) repeating = null
      remove
    }
  }
}

internal enum class GridStep { UP, DOWN, LEFT, RIGHT }

internal data class GridCell(val index: Int, val column: Int)

internal fun gridDestination(
  index: Int, count: Int, columns: Int, preferred: Int?, step: GridStep, rtl: Boolean,
): GridCell? {
  if (columns <= 0 || index !in 0 until count) return null
  return when (step) {
    GridStep.UP, GridStep.DOWN -> {
      val column = preferred ?: (index % columns)
      val next = adjacentLibraryRow(index, count, columns, column, if (step == GridStep.UP) -1 else 1)
      next?.let { GridCell(it, column) }
    }
    GridStep.LEFT, GridStep.RIGHT -> {
      val next = index + if ((step == GridStep.RIGHT) != rtl) 1 else -1
      if (next in 0 until count && next / columns == index / columns) GridCell(next, next % columns) else null
    }
  }
}

/** One monotonically changing lease per grid. A command never regains authority on A→B→A. */
internal class GridEpoch {
  var value = 0L
    private set
  fun advance(): Long = ++value
  fun owns(token: Long) = token == value
}
