package com.rfandango.haku_x

import android.os.Handler
import android.os.SystemClock

internal class HudTicker(private val handler:Handler,private val pacer:OverlayPacer,
    private val retry:Long,private val render:()->Long):Runnable {
  private var wanted=0L
  fun start(delay:Long=0) { stop(); handler.postDelayed(this,delay) }
  fun stop() { handler.removeCallbacks(this); wanted=0 }
  override fun run() {
    if(wanted==0L) wanted=SystemClock.uptimeMillis()
    if(!pacer.mayDraw(wanted)) { handler.postDelayed(this,retry); return }
    wanted=0
    handler.postDelayed(this,render())
  }
}
