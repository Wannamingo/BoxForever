package com.rfandango.haku_x.ui.library

/** Available space in dp after insets and toolbar. No model or density assumptions. */
internal data class CompactLayout(val columns: Int, val rows: Int, val rowHeight: Float) {
  // LazyGrid is row-major. Each screen reads down its first column, then down its second.
  fun <T> arrange(items: List<T>): List<T> {
    if (columns == 1) return items
    return buildList(items.size) {
      for (start in items.indices step rows * 2) {
        val count = minOf(rows * 2, items.size - start)
        val half = (count + 1) / 2
        repeat(count) { i -> add(items[start + i / 2 + (i % 2) * half]) }
      }
    }
  }
}

internal fun compactLayout(width: Float, height: Float, fontScale: Float): CompactLayout {
  val scale = fontScale.coerceAtLeast(1f)
  val columns = if (width >= 200f + 340f * scale) 2 else 1
  val minHeight = maxOf(48f, 10f + 36f * scale)
  val available = (height - 12f).coerceAtLeast(0f)
  val rows = ((available + 2f) / (minHeight + 2f)).toInt().coerceAtLeast(1)
  return CompactLayout(columns, rows, ((available + 2f) / rows - 2f).coerceIn(minHeight, minHeight + 10f))
}

internal data class DrumLayout(val stacked: Boolean, val wheelShare: Float, val gap: Float)

internal fun drumLayout(width: Float, height: Float, fontScale: Float): DrumLayout {
  val scale = fontScale.coerceAtLeast(1f)
  val stacked = height >= 300f && (width < 340f || height > width * 1.18f ||
    (width < 420f * scale && height > width * .85f))
  val share = when {
    stacked -> .46f
    width >= 760f * scale -> .39f
    width >= 520f * scale -> .49f
    else -> .60f
  }
  return DrumLayout(stacked, share, if (width < 480f || height < 300f) 4f else 10f)
}
