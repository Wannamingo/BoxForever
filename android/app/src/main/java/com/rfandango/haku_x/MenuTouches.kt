package com.rfandango.haku_x

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.rfandango.haku_x.data.MenuPolicy.Display
import kotlin.math.abs

/** Observe the touch stream without taking pointers from the pad, camera or editor. */
internal class MenuTouches(
  private val view: View,
  private val free: (Float, Float) -> Boolean,
  private val gestureArea: (Float, Float) -> Boolean,
  private val open: () -> Unit,
) {
  private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
  private var display = Display.VISIBLE
  private var timeout = 5000L
  private var gesture = false
  private var eligible = false
  private var safeForHold = false
  private var fingers = 0
  private val ids = IntArray(3)
  private val xs = FloatArray(3)
  private val ys = FloatArray(3)
  var visible = true
    private set(value) {
      if (field != value) {
        field = value
        view.invalidate()
      }
    }

  private val hide = Runnable { visible = false }
  private val hold = Runnable {
    if (eligible && fingers == 3 && view.hasWindowFocus() && view.isShown) {
      eligible = false
      open()
    }
  }

  fun configure(next: Display, seconds: Int, threeFingers: Boolean) {
    display = next
    timeout = seconds * 1000L
    gesture = threeFingers
    reset()
  }

  fun reset() {
    cancel()
    visible = display != Display.HIDDEN
    schedule()
  }

  fun cancel() {
    view.removeCallbacks(hide)
    view.removeCallbacks(hold)
    fingers = 0
    eligible = false
  }

  private fun schedule() {
    if (display == Display.TIMED && visible) view.postDelayed(hide, timeout)
  }

  fun observe(e: MotionEvent) {
    if (display != Display.TIMED && !gesture) return
    when (e.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
          cancel()
          eligible = true
          safeForHold = gesture
        }
        val index = e.actionIndex
        val x = e.getX(index)
        val y = e.getY(index)
        if (fingers >= 3 || (!gesture && fingers > 0) || !free(x, y)) eligible = false
        if (safeForHold && !gestureArea(x, y)) safeForHold = false
        if (eligible) {
          ids[fingers] = e.getPointerId(index)
          xs[fingers] = x
          ys[fingers] = y
        }
        fingers++
        if (eligible && safeForHold && fingers == 3) view.postDelayed(hold, 1000L)
        else view.removeCallbacks(hold)
      }
      MotionEvent.ACTION_MOVE -> if (eligible && !still(e)) {
        eligible = false
        view.removeCallbacks(hold)
      }
      MotionEvent.ACTION_POINTER_UP -> {
        eligible = false
        view.removeCallbacks(hold)
      }
      MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
        if (e.actionMasked == MotionEvent.ACTION_UP && eligible && fingers == 1 &&
          display == Display.TIMED && e.eventTime - e.downTime <= ViewConfiguration.getLongPressTimeout() &&
          still(e)) visible = true
        cancel()
        schedule()
      }
    }
  }

  private fun still(event: MotionEvent): Boolean {
    for (i in 0 until fingers) {
      val index = event.findPointerIndex(ids[i])
      if (index < 0 || abs(event.getX(index) - xs[i]) > slop || abs(event.getY(index) - ys[i]) > slop) return false
    }
    return true
  }
}
