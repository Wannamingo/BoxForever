package com.rfandango.haku_x.input

import kotlin.math.hypot

/** Converts touch velocity into the right stick's radial range. */
internal class SwipeLook(private val output: (Float, Float) -> Unit) {
  private var lastX = 0f
  private var lastY = 0f
  private var lastTime = 0L
  private var moving = false

  fun begin(x: Float, y: Float, time: Long) {
    idle()
    lastX = x
    lastY = y
    lastTime = time
  }

  /** Returns true only when actual motion warrants extending the neutral timeout. */
  fun move(x: Float, y: Float, time: Long, height: Int): Boolean {
    if (height <= 0) return false
    val dx = x - lastX
    val dy = y - lastY
    val distance = hypot(dx, dy)
    if (distance < height * 0.0012f) return false
    val elapsed = (time - lastTime).coerceIn(8, 32)
    lastX = x
    lastY = y
    lastTime = time

    val speed = distance / height * (1000f / elapsed)
    // Keep deliberate slow swipes above the game's stick dead zone.
    val amount = (0.24f + 0.76f * speed / 2f).coerceAtMost(1f)
    moving = true
    output(dx / distance * amount, dy / distance * amount)
    return true
  }

  fun idle() {
    if (!moving) return
    moving = false
    output(0f, 0f)
  }
}
