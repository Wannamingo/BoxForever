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

internal const val DRUM_STEP_MS = 185
internal const val DRUM_REPEAT_MS = 210

/** Fractions of the visible surface, after the toolbar, insets and hints. */
internal data class DrumLayout(
  val dialShare: Float,
  val captionHeight: Float,
  val reelShare: Float,
  val neighbours: Boolean,
  val stackedReel: Boolean,
)

internal fun drumLayout(width: Float, height: Float, fontScale: Float): DrumLayout {
  val scale = fontScale.coerceAtLeast(1f)
  val tall = height > width * 1.24f
  val compact = width < 360f * scale
  val caption = maxOf(70f * scale, height * .26f).coerceAtMost(height * .42f)
  return DrumLayout(
    dialShare = if (compact) .57f else .54f,
    captionHeight = caption,
    reelShare = if (compact) .40f else .45f,
    neighbours = height >= 230f * scale && !tall,
    stackedReel = tall,
  )
}

/** Project a card rotating around the horizontal axle. Units are multiples of card height.
 * Match the 720 px study: 358 px tall, radius 293 px, focal length 1030 px.
 */
internal data class ReelPose(
  val center: Float, val angle: Float, val scale: Float, val verticalScale: Float, val camera: Float, val alpha: Float,
)

internal fun reelPose(distance: Float): ReelPose {
  val angle = distance.coerceIn(-1.22f, 1.22f) * 66f
  val radians = Math.toRadians(angle.toDouble())
  val radius = 293f / 358f
  val lens = 1030f / 358f
  val cosine = kotlin.math.cos(radians).toFloat()
  val sine = kotlin.math.sin(radians).toFloat()
  val depth = radius * (1f - cosine)
  val scale = lens / (lens + depth)
  val center = radius * sine * scale
  // The card pivots about its own centre. Compensate for the view from the drum's
  // optical axis so the near edge doesn't overlap the face of the next card.
  val tangent = cosine - center * sine / lens
  val tilt = Math.toDegrees(kotlin.math.atan2(sine, tangent).toDouble()).toFloat()
  val verticalScale = kotlin.math.hypot(sine, tangent) * scale
  val u = kotlin.math.abs(distance)
  val alpha = (1f - .61f * u.coerceAtMost(1f)) * ((1.22f - u) / .22f).coerceIn(0f, 1f)
  return ReelPose(center, -tilt, scale, verticalScale, lens, alpha)
}

/** Fade repeated titles out at the far side of a short list. */
internal fun arcOpacity(distance: Float, count: Int): Float {
  val depth = kotlin.math.abs(distance)
  val end = if (count < 3) 2.5f else minOf(2.5f, count / 2f)
  return ((end - depth) / .5f).coerceIn(0f, 1f) * (1f - .16f * depth).coerceAtLeast(0f)
}
