package com.rfandango.haku_x.data

import kotlin.math.abs

enum class HudPosition { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

data class HudOptions(
  val enabled: Boolean = true,
  val preset: Int = 0,
  val interval: Int = 500,
  val graph: Boolean = false,
  val automaticColor: Boolean = true,
  val drag: Boolean = false,
  val load: Boolean = false,
  val textSize: Int = 11,
  val position: HudPosition = HudPosition.TOP_LEFT,
  val background: Int = 40,
  val cpu: Boolean = true,
  val gpu: Boolean = true,
  val battery: Boolean = true,
  val speed: Boolean = true,
  val guestFps: Boolean = true,
  val queuedFps: Boolean = true,
  val displayedFps: Boolean = true,
  val hitchMarker: Boolean = true,
  val colorMetrics: Boolean = true,
) {
  fun colorTarget(cap:Int,reference:Int) = when {
    !automaticColor || cap <= 0 -> reference
    reference > 0 -> minOf(cap,reference)
    cap<=60 -> cap
    else -> 0
  }
  fun effective() = if (preset == 0) this else copy(
    guestFps = preset == 4, queuedFps = preset == 4, displayedFps = true,
    cpu = preset >= 3, gpu = preset >= 3, battery = preset == 4, speed = preset >= 2,
    graph = preset == 4, load = preset >= 3, hitchMarker = preset == 4)
  val temperatures get() = cpu || gpu || battery
  internal val frameRates get() = guestFps || queuedFps || displayedFps
  internal val hasMetrics get() = frameRates || speed || temperatures || graph || load
  fun sanitized() = copy(textSize = textSize.coerceIn(8, 18), background = background.coerceIn(0, 100))
}

internal enum class HudRating {
  GOOD, FAIR, POOR;

  companion object {
    fun speed(percent: Float?): HudRating? {
      if (percent == null || !percent.isFinite() || percent < 0f) return null
      return fromPercent(100.0 - abs(percent - 100f))
    }

    fun fps(rate: Double, reference: Int): HudRating? =
      if (reference > 0 && rate.isFinite() && rate >= 0.0) fromPercent(rate * 100.0 / reference) else null

    private fun fromPercent(percent: Double) = when {
      percent >= 95.0 -> GOOD
      percent >= 85.0 -> FAIR
      else -> POOR
    }
  }
}
