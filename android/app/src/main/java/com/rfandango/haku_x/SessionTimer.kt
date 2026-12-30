package com.rfandango.haku_x

import android.os.Handler

/** A paused or restarted session never inherits a callback from its predecessor. */
internal class SessionTimer(private val handler:Handler,private val action:()->Unit) {
  private var current:Runnable?=null
  fun stop() {
    current?.let { handler.removeCallbacks(it) }
    current=null
  }
  fun start(interval:Long) {
    stop()
    if(interval<=0L) return
    val job=object:Runnable {
      override fun run() {
        if(current!==this) return
        action()
        if(current===this) handler.postDelayed(this,interval)
      }
    }
    current=job
    handler.postDelayed(job,interval)
  }
}
