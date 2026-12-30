package com.rfandango.haku_x

import kotlin.math.abs
import kotlin.math.roundToInt

/** Chooses only modes listed for the current resolution. Rates are in Hz. */
internal object MovieRefreshPolicy {
  fun choose(fps: Float, current: Float, rates: List<Float>): Float? {
    if (!fps.isFinite() || fps !in 5f..120f) return null
    val usable = rates.filter { hz -> hz >= fps - 0.1f &&
      listOf(50,60,90,100,120).any { abs(hz - it) < 0.5f } }
    fun exact(hz: Float) = abs(hz / fps - (hz / fps).roundToInt()) < 0.008f
    if (current >= fps - 0.1f && exact(current)) return current
    return usable.filter(::exact).minByOrNull { abs(it - current) }
      ?: usable.maxOrNull()?.takeIf { it > current + 0.5f } ?: current
  }
}
