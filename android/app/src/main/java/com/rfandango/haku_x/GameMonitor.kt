package com.rfandango.haku_x

import android.view.MotionEvent
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.graphics.Color
import android.widget.TextView
import com.rfandango.haku_x.data.*
import android.view.View
import com.rfandango.haku_x.data.PresentationMetrics
import java.io.File

internal class GameMonitor {
  private val plot = StringBuilder()
  private val sensor by lazy {
    (listOf(File("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")) +
      File("/sys/class/devfreq").listFiles().orEmpty().filter {
        it.name.contains("gpu",true) || it.name.contains("mali",true)
      }.map { File(it,"load") }).firstOrNull { it.canRead() }
  }
  private val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
  private var lastPoll=-1000L
  @Volatile private var cached=""
  private val pending=java.util.concurrent.atomic.AtomicBoolean()
  fun close() { worker.shutdownNow() }
  fun gpu():String {
    val now=android.os.SystemClock.elapsedRealtime()
    if(!worker.isShutdown && now-lastPoll>=1000 && pending.compareAndSet(false,true)) {
      lastPoll=now
      worker.execute {
        try { cached=sampleGpu() } finally { pending.set(false) }
      }
    }
    return cached
  }
  private fun sampleGpu() = runCatching {
    val percent = sensor?.readText()?.trim()?.substringBefore("%")?.trim()?.toIntOrNull()
    if (percent != null && percent in 0..100) "GPU $percent%" else ""
  }.getOrDefault("")
  fun graph(frames: PresentationMetrics.Intervals): String {
    val ms = frames.p95Us / 1000.0
    plot.append("▁▂▃▄▅▆▇█"[(ms / 8).toInt().coerceIn(0,7)])
    if (plot.length > 22) plot.deleteCharAt(0)
    val low = if(frames.lowMilli>0) " · 1%% Low %.1f FPS".format(frames.lowMilli/1000.0) else ""
    return "Xbox p95 %.1f ms%s\n%s".format(ms,low,plot)
  }
  fun update(view:TextView,options:HudOptions,reference:Int,cap:Int,temperature:String) {
    val context=view.context
    val colorTarget = options.colorTarget(cap,reference)
    val line = SpannableStringBuilder()

    fun appendMetric(text: String, rating: HudRating? = null) {
      if (text.isEmpty()) return
      if (line.isNotEmpty()) line.append(" | ")
      val start = line.length
      line.append(text)
      if (options.colorMetrics && rating != null) {
        val color = when (rating) {
          HudRating.GOOD -> Color.rgb(118, 236, 139)
          HudRating.FAIR -> Color.rgb(255, 181, 82)
          HudRating.POOR -> Color.rgb(255, 117, 117)
        }
        line.setSpan(ForegroundColorSpan(color), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
    }

    val movie = if (options.frameRates || options.graph) NativeCoreActivity.nativeMovieMilliFps(0f) else 0
    if (movie > 0) {
      val rate = if (movie % 1000 == 0) (movie / 1000).toString() else "%.2f".format(movie / 1000.0)
      appendMetric(context.getString(R.string.hud_movie_rate, rate))
    } else if (options.frameRates || options.graph) {
      val frames = PresentationMetrics.from(NativeCoreActivity.nativeGetPresentationStats(false, !options.graph && !options.hitchMarker))
      val guest = frames?.guest?.takeIf { options.guestFps }
      val queued = frames?.queued?.takeIf { options.queuedFps }
      val displayed = frames?.displayed?.takeIf { options.displayedFps }
      displayed?.let { appendMetric(context.getString(R.string.hud_displayed_fps, it.fps), HudRating.fps(it.fps, colorTarget)) }
      if(options.displayedFps && displayed==null && !options.guestFps && !options.queuedFps)
        (frames?.queued ?: frames?.guest)?.let {
          appendMetric(context.getString(R.string.fps_estimate,it.fps),HudRating.fps(it.fps,colorTarget))
        }
      guest?.let { appendMetric(context.getString(R.string.hud_guest_fps, it.fps), HudRating.fps(it.fps, colorTarget)) }
      queued?.let { appendMetric(context.getString(R.string.hud_queued_fps, it.fps), HudRating.fps(it.fps, colorTarget)) }
      if (options.graph) frames?.guest?.let { appendMetric(graph(it)) }
      if (options.hitchMarker && listOfNotNull(guest, queued, displayed).any { it.hasHitch }) line.append(" *")
    }
    if (options.speed) {
      NativeCoreActivity.nativeGetFrameStats()?.takeIf { it.size >= 3 }?.let { stats ->
        val speed = EmulationSpeed.read(stats, reference)
        if (speed.paused) appendMetric(context.getString(R.string.hud_speed_paused))
        else appendMetric(context.getString(R.string.hud_clock_value, EmulationSpeed.percent(speed.clockPercent)),
          HudRating.speed(speed.clockPercent))
        if (movie == 0 && speed.referenceFps > 0) {
          appendMetric(context.getString(R.string.hud_frame_speed_value,
            EmulationSpeed.percent(speed.framePercent), speed.referenceFps), HudRating.speed(speed.framePercent))
        }
      }
    }
    if (options.load) appendMetric(gpu())
    appendMetric(temperature)
    view.text = line
    view.visibility = if (line.isNotEmpty()) View.VISIBLE else View.GONE
  }

  fun attach(view: View) {
    var dx=0f
    var dy=0f
    view.setOnTouchListener { v,e ->
      val parent=v.parent as? View ?: return@setOnTouchListener false
      when(e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { dx=v.x-e.rawX; dy=v.y-e.rawY }
        MotionEvent.ACTION_MOVE -> {
          v.x=(dx+e.rawX).coerceIn(0f,(parent.width-v.width).coerceAtLeast(0).toFloat())
          v.y=(dy+e.rawY).coerceIn(0f,(parent.height-v.height).coerceAtLeast(0).toFloat())
        }
      }
      true
    }
  }
}
