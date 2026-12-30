package com.rfandango.haku_x

import android.os.Handler
import android.os.SystemClock
import android.util.Log

/** Window preference only. Android may decline the request. Never change Xbox timing. */
internal class MovieDisplay(private val activity: NativeCoreActivity, private val handler: Handler) : Runnable {
  private var originalId = 0
  private var originalRate = 0f
  private var lastMode = 0
  private var lastRate = 0
  private var lastVideo = 0L
  private var changed = false

  fun start(automatic: Boolean) {
    handler.removeCallbacks(this)
    changed = false
    lastRate = 0
    if (!automatic) return
    originalId = activity.window.attributes.preferredDisplayModeId
    originalRate = activity.window.attributes.preferredRefreshRate
    handler.postDelayed(this, 250)
  }

  fun stop() {
    handler.removeCallbacks(this)
    restore()
  }

  private fun applyMode(id: Int, rate: Float) {
    val window = activity.window
    window.attributes = window.attributes.apply {
      preferredDisplayModeId = id
      preferredRefreshRate = rate
    }
    Log.i("BF-Movie", "Window preference id=$id hz=$rate")
  }

  private fun restore() {
    if (changed) applyMode(originalId, originalRate)
    changed = false
    lastRate = 0
  }

  @Suppress("DEPRECATION")
  override fun run() {
    val display = activity.windowManager.defaultDisplay
    val current = display.mode
    val changeHz = if (current.modeId != lastMode) current.refreshRate else 0f
    lastMode = current.modeId
    val rate = NativeCoreActivity.nativeMovieMilliFps(changeHz)
    val now = SystemClock.uptimeMillis()
    if (rate > 0) {
      lastVideo = now
      if (rate != lastRate) {
        lastRate = rate
        val modes = display.supportedModes.filter {
          it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        val hz = MovieRefreshPolicy.choose(rate / 1000f, current.refreshRate, modes.map { it.refreshRate })
        val target = modes.firstOrNull { it.refreshRate == hz }
        if (target != null && target.modeId != current.modeId) {
          applyMode(target.modeId, target.refreshRate)
          changed = true
        }
      }
    } else if (lastRate != 0 && now - lastVideo >= 500) {
      // Do not switch back and forth during short gaps between consecutive logos.
      restore()
    }
    handler.postDelayed(this, 200)
  }
}
