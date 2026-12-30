package com.rfandango.haku_x

import android.app.Activity
import androidx.compose.ui.graphics.toArgb
import android.os.SystemClock
import android.view.Gravity
import android.widget.*

internal class ExitHold(private val host: Activity) {
  private val colors = com.rfandango.haku_x.ui.theme.gamePalette(host)
  private val parent get() = host.window.decorView as android.view.ViewGroup
  private val bar = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply { max = 3000; progressTintList=android.content.res.ColorStateList.valueOf(colors.primary.toArgb()) }
  private val text = TextView(host).apply { gravity = Gravity.CENTER; setTextColor(colors.onSurface.toArgb()) }
  private val panel = LinearLayout(host).apply {
    orientation = LinearLayout.VERTICAL
    background=android.graphics.drawable.GradientDrawable().apply {
      setColor(this@ExitHold.colors.surfaceContainerHigh.toArgb())
      cornerRadius=18f*resources.displayMetrics.density
    }
    setPadding(32, 16, 32, 16)
    addView(text)
    addView(bar, -1, -2)
  }
  private var tick: Runnable? = null
  fun cancel() {
    tick?.let { panel.removeCallbacks(it); parent.removeView(panel) }
    tick = null
  }
  fun start(done: () -> Unit) {
    cancel()
    val start = SystemClock.uptimeMillis()
    parent.addView(panel, FrameLayout.LayoutParams((parent.width * .65f).toInt(), -2, Gravity.CENTER))
    tick = object : Runnable {
      override fun run() {
        if (tick !== this) return
        if (!host.hasWindowFocus() || host.isFinishing) return cancel()
        val ms = (SystemClock.uptimeMillis() - start).toInt()
        if (ms >= bar.max) { cancel(); done(); return }
        bar.progress = ms
        text.text = host.getString(R.string.hold327,(bar.max-ms+999)/1000)
        panel.postDelayed(this, 32)
      }
    }
    tick?.run()
  }
}
