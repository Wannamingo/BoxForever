package com.rfandango.haku_x

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.rfandango.haku_x.data.RewindHistory
import java.io.File
import java.util.concurrent.Executors

/** Owns the current game process's capture loop. The UI and its clock live on the main thread. */
internal class GameRewind(
  private val activity: NativeCoreActivity,
  private val handler: Handler,
  resumedSession: String?,
  resumedFrom: String?,
  private val showDialog: (AlertDialog.Builder) -> AlertDialog,
  private val copyFrame: ((Bitmap?) -> Unit) -> Unit,
  private val canCapture: () -> Boolean,
  private val pauseChanged: () -> Unit,
  private val restore: (String, String) -> Unit,
) {
  private val worker = Executors.newSingleThreadExecutor()
  private val cache = activity.cacheDir
  private val history = resumedSession?.takeIf(RewindHistory.sessionId::matches)?.let { RewindHistory(cache, it) }
    ?: RewindHistory(cache)
  private var resumed = history.restoredPoint(resumedFrom)
  private var elapsed = resumed?.timeMs ?: 0L
  private var startedAt: Long? = null
  private var next = elapsed + INTERVAL_MS
  private var points = emptyList<RewindHistory.Point>()
  private var enabled = resumed != null
  private var bufferingAudio = false
  private var unavailable: Int? = null
  private var closed = false
  private var working = false
  private var moveTimeline: ((Int) -> Unit)? = null
  var saving = false
    private set

  init {
    worker.execute {
      if (resumedSession == null) {
        // A killed process may leave a temporary history. Drop it on a fresh game launch.
        runCatching(history::discardStale)
      }
    }
  }

  private fun position() = elapsed + (startedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L)

  fun setPlaying(playing: Boolean) {
    if (closed) return
    if (bufferingAudio != enabled) {
      activity.setRewindAudioBuffer(enabled)
      bufferingAudio = enabled
    }
    if (playing && enabled && startedAt == null) startedAt = SystemClock.elapsedRealtime()
    if ((!playing || !enabled) && startedAt != null) {
      elapsed = position()
      startedAt = null
    }
    handler.removeCallbacks(tick)
    if (startedAt != null && !working) handler.postDelayed(tick, POLL_MS)
  }

  private val tick = object : Runnable {
    override fun run() {
      if (startedAt == null || !enabled || working || closed) return
      if (!canCapture()) {
        handler.postDelayed(this, POLL_MS)
        return
      }
      val origin = resumed
      if (origin != null) {
        // The new core has presented a frame: the chosen branch loaded successfully.
        resumed = null
        runWork {
          history.trim(origin.timeMs, cutFuture = true).also {
            Log.i(TAG, "restored checkpoint at ${origin.timeMs} ms, kept ${it.size} points")
          }
        }
        return
      }
      val now = position()
      if (now < next) {
        handler.postDelayed(this, minOf(next - now, POLL_MS))
        return
      }
      next = now + INTERVAL_MS
      capture(now)
    }
  }

  private fun runWork(task: () -> List<RewindHistory.Point>) {
    working = true
    worker.execute {
      val result = runCatching(task)
      handler.post {
        if (closed) return@post
        working = false
        result.onSuccess { points = it }.onFailure { failure(it, R.string.rewind_record_error) }
        setPlaying(startedAt != null)
      }
    }
  }

  private fun capture(timeMs: Long, onPrepared: ((Boolean) -> Unit)? = null) {
    working = true
    copyFrame { frame ->
      if (closed || (onPrepared == null && startedAt == null) || !canCapture()) {
        frame?.recycle()
        working = false
        onPrepared?.invoke(false)
        setPlaying(startedAt != null)
        return@copyFrame
      }
      saving = true
      val point = history.point(timeMs)
      worker.execute {
        val begin = SystemClock.elapsedRealtime()
        val result = runCatching {
          history.prepare()
          if (!history.hasSpace()) throw NoSpace()
          activity.saveRewindState(point.state.absolutePath)?.let { error(it) }
          if (frame != null) runCatching {
            point.preview.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 82, it) }
          }
          history.trim(timeMs).also { list ->
            if (point !in list) throw NoSpace()
            Log.i(TAG, "captured ${list.size} points, last ${point.state.length()} bytes in ${SystemClock.elapsedRealtime() - begin} ms")
          }
        }
        frame?.recycle()
        handler.post {
          if (closed) return@post
          working = false
          saving = false
          pauseChanged()
          result.onSuccess { points = it }.onFailure {
            failure(it, if (it is NoSpace) R.string.rewind_no_space else R.string.rewind_record_error)
          }
          onPrepared?.invoke(result.isSuccess)
          setPlaying(startedAt != null)
        }
      }
    }
  }

  private fun failure(error: Throwable, message: Int) {
    unavailable = message
    Log.w(TAG, "Rewind paused", error)
    enabled = false
    setPlaying(false)
  }

  fun show(back: Boolean = false) {
    if (closed) return
    moveTimeline?.let {
      if (back) it(-1)
      return
    }
    if (working) {
      Toast.makeText(activity, R.string.rewind_wait, Toast.LENGTH_SHORT).show()
      return
    }
    if (enabled || points.isNotEmpty()) {
      timeline(back)
      return
    }
    showDialog(AlertDialog.Builder(activity).setTitle(R.string.rewind_title)
      .setMessage(unavailable ?: R.string.rewind_intro)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.rewind_start) { _, _ -> startRecording() })
  }

  private fun startRecording() {
    val progress = showDialog(AlertDialog.Builder(activity).setCancelable(false)
      .setView(BusyView(activity, activity.getString(R.string.rewind_preparing)).view))
    unavailable = null
    val now = position()
    next = now + INTERVAL_MS
    // Seed cache files while the player is still in the pause menu.
    capture(now) { prepared ->
      enabled = prepared
      progress.dismiss()
      val message = if (prepared) R.string.rewind_recording else unavailable ?: R.string.rewind_record_error
      Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }
  }

  fun stepForward(): Boolean {
    val move = moveTimeline ?: return false
    move(1)
    return true
  }

  private fun timeline(back: Boolean) {
    val list = points.filter { it.state.isFile }
    val now = position()
    val density = activity.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    val panel = LinearLayout(activity).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setPadding(dp(20), dp(6), dp(20), dp(4))
    }
    val label = TextView(activity).apply { gravity = Gravity.CENTER; textSize = 16f }
    val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    val slider = SeekBar(activity).apply {
      max = list.size
      progress = if (back) (max - 1).coerceAtLeast(0) else max
      keyProgressIncrement = 1
      isFocusableInTouchMode = true
    }
    if (list.isNotEmpty()) {
      panel.addView(image, LinearLayout.LayoutParams(-1, dp(115)))
      panel.addView(slider, LinearLayout.LayoutParams(-1, dp(48)))
    }
    panel.addView(label)
    var dialog: AlertDialog? = null
    var preview: Bitmap? = null
    var live: Bitmap? = null
    var dismissed = false
    fun render() {
      val point = list.getOrNull(slider.progress)
      image.setImageDrawable(null)
      preview?.recycle()
      preview = point?.preview?.takeIf(File::isFile)?.let { BitmapFactory.decodeFile(it.path) }
      image.setImageBitmap(if (point == null) live else preview)
      label.text = when {
        point != null -> activity.getString(R.string.rewind_seconds_ago, (now - point.timeMs).coerceAtLeast(0L) / 1000.0)
        list.isNotEmpty() -> activity.getString(R.string.rewind_live)
        else -> activity.getString(unavailable ?: R.string.rewind_wait_points)
      }
      slider.contentDescription = label.text
      dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = point != null
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
      override fun onProgressChanged(view: SeekBar, progress: Int, fromUser: Boolean) = render()
      override fun onStartTrackingTouch(view: SeekBar) = Unit
      override fun onStopTrackingTouch(view: SeekBar) = Unit
    })
    val builder = AlertDialog.Builder(activity).setTitle(R.string.rewind_title).setView(panel)
      .setNegativeButton(R.string.rewind_close, null)
      .setNeutralButton(R.string.rewind_stop) { _, _ -> stop() }
    if (list.isNotEmpty()) builder.setPositiveButton(R.string.rewind_resume_here) { _, _ ->
      list.getOrNull(slider.progress)?.let(::resumeAt)
    }
    val opened = showDialog(builder)
    dialog = opened
    moveTimeline = { delta -> slider.progress = (slider.progress + delta).coerceIn(0, slider.max) }
    opened.setOnKeyListener { _, key, event ->
      if (activity.handleTimelineShortcut(event)) return@setOnKeyListener true
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            val resume = opened.getButton(AlertDialog.BUTTON_POSITIVE)
            if (key == KeyEvent.KEYCODE_BUTTON_A && resume?.isEnabled == true) resume.performClick()
            else opened.dismiss()
          }
          true
        }
        else -> false
      }
    }
    opened.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
      override fun onViewAttachedToWindow(view: View) = Unit
      override fun onViewDetachedFromWindow(view: View) {
        dismissed = true
        moveTimeline = null
        image.setImageDrawable(null)
        preview?.recycle()
        live?.recycle()
      }
    })
    slider.setOnKeyListener { _, key, event ->
      val delta = when (key) {
        KeyEvent.KEYCODE_DPAD_LEFT -> -1
        KeyEvent.KEYCODE_DPAD_RIGHT -> 1
        else -> return@setOnKeyListener false
      }
      if (event.action == KeyEvent.ACTION_DOWN) slider.progress = (slider.progress + delta).coerceIn(0, slider.max)
      true
    }
    render()
    if (list.isNotEmpty()) {
      slider.requestFocus()
      copyFrame { frame ->
        if (dismissed) frame?.recycle()
        else {
          live = frame
          if (slider.progress == slider.max) image.setImageBitmap(live)
        }
      }
    }
  }

  private fun resumeAt(point: RewindHistory.Point) {
    val busy = showDialog(AlertDialog.Builder(activity).setCancelable(false)
      .setView(BusyView(activity, activity.getString(R.string.rewind_loading)).view))
    working = true
    worker.execute {
      val checked = runCatching {
        activity.checkCoreState(point.state.absolutePath)?.let { error(it) }
        check(!history.missingBlobs(point))
        val held = RelaunchActivity.heldFrame(activity)
        runCatching { point.preview.copyTo(held, overwrite = true) }.onFailure { held.delete() }
      }
      handler.post {
        if (closed) return@post
        working = false
        checked.onSuccess { restore(point.state.absolutePath, history.id) }
          .onFailure { Log.w(TAG, "Could not restore a rewind point", it) }
        busy.dismiss()
        if (checked.isFailure) {
          showDialog(AlertDialog.Builder(activity).setTitle(R.string.rewind_title)
            .setMessage(R.string.rewind_load_error).setPositiveButton(android.R.string.ok, null))
        }
      }
    }
  }

  private fun stop() {
    enabled = false
    unavailable = null
    setPlaying(false)
    points = emptyList()
    runWork { history.clear(); emptyList() }
  }

  fun close(keepHistory: Boolean) {
    closed = true
    if (bufferingAudio) activity.setRewindAudioBuffer(false)
    handler.removeCallbacks(tick)
    if (!keepHistory) worker.execute { history.clear() }
    worker.shutdown()
  }

  private class NoSpace : IllegalStateException("Rewind storage limit reached")

  companion object {
    private const val TAG = "BoxForever-Rewind"
    private const val POLL_MS = 250L
    private const val INTERVAL_MS = 2_500L
  }
}
