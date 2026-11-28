package com.rfandango.haku_x

import android.view.Choreographer
import kotlin.math.roundToInt

/** Temporary viewport control on the UI thread. The game keeps running while it pans. */
internal class GameLoupe(private val present: (enabled: Boolean, x: Int, y: Int) -> Unit) :
  Choreographer.FrameCallback {
  var owner: Int? = null
    private set
  private var x = 0f
  private var y = 0f
  private var stickX = 0
  private var stickY = 0
  private var framePending = false
  private var lastFrameNs = 0L

  fun start(deviceId: Int) {
    owner = deviceId
    x = 0f
    y = 0f
    present(true, 0, 0)
  }

  fun stick(x: Int, y: Int) {
    if (owner == null) return
    stickX = x
    stickY = -y // Xbox positive Y points up, screen positive Y points down.
    if (x == 0 && y == 0) cancelFrame() else requestFrame()
  }

  fun stop() {
    if (owner == null) return
    owner = null
    cancelFrame()
    present(false, 0, 0)
  }

  override fun doFrame(frameTimeNanos: Long) {
    framePending = false
    if (owner == null) return
    if (lastFrameNs != 0L) {
      val seconds = ((frameTimeNanos - lastFrameNs) * 1e-9f).coerceIn(0f, 0.05f)
      val factor = 1.6f * seconds / SCALE
      val nx = (x + stickX * factor).coerceIn(-1f, 1f)
      val ny = (y + stickY * factor).coerceIn(-1f, 1f)
      if (nx == x && ny == y) {
        lastFrameNs = 0L
        return
      }
      present(true, (nx * SCALE).roundToInt(), (ny * SCALE).roundToInt())
      x = nx
      y = ny
    }
    lastFrameNs = frameTimeNanos
    requestFrame()
  }

  private fun requestFrame() {
    if (framePending) return
    framePending = true
    Choreographer.getInstance().postFrameCallback(this)
  }

  private fun cancelFrame() {
    if (framePending) Choreographer.getInstance().removeFrameCallback(this)
    framePending = false
    lastFrameNs = 0L
  }

  private companion object { const val SCALE = 32767f }
}
