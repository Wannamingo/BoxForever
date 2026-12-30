package com.rfandango.haku_x

import android.graphics.Color
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.roundToInt

internal fun creditOpacity(percent: Int): Float = percent.coerceIn(1, 100) / 100f
internal fun creditAlpha(percent: Int): Int = (255 * creditOpacity(percent)).roundToInt()

/** Keep the caption text, panel background and provider credit independent. */
internal fun LinearLayout.addTranslationCredit(percent: Int, onDark: Boolean = true): ImageView {
  val density = resources.displayMetrics.density
  fun dp(n: Int) = (n * density).roundToInt()
  val credit = ImageView(context).apply {
    setImageResource(if (onDark) R.drawable.bf_google_white else R.drawable.bf_google_greyscale)
    contentDescription = context.getString(R.string.tr_google_credit)
    setBackgroundColor(Color.TRANSPARENT)
    imageAlpha = creditAlpha(percent)
    scaleType = ImageView.ScaleType.FIT_CENTER
    setPadding(dp(4), 0, dp(4), dp(5))
  }
  addView(credit, LinearLayout.LayoutParams(dp(184), dp(21)).apply {
    gravity = android.view.Gravity.CENTER_HORIZONTAL
  })
  return credit
}
