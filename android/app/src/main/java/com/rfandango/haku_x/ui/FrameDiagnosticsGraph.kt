package com.rfandango.haku_x.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.FrameDiagnostics
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/** Three aligned timelines with a common millisecond scale. */
internal class FrameDiagnosticsGraph(context: Context) : View(context) {
  private val density = resources.displayMetrics.density
  private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
  }
  private val strokes = Paint(Paint.ANTI_ALIAS_FLAG)
  private val labels = intArrayOf(R.string.frame_diag_guest, R.string.frame_diag_queued, R.string.frame_diag_displayed)
  private val colors = intArrayOf(0xff9ee96e.toInt(), 0xff86dfff.toInt(), 0xffffce7e.toInt())
  private val names = labels.map(context::getString)
  private var lastValues = emptyList<String>()
  private var peakLimitMs = 50
  private var scale = ""
  private var footer = ""
  private var axis = ""
  private var generationCounts = ""
  private var generationStatus = ""
  private var sample: FrameDiagnostics? = null

  init {
    setBackgroundColor(0xe5101b14.toInt())
    isFocusable = false
  }

  fun render(snapshot: FrameDiagnostics?) {
    sample = snapshot
    val maxUs = snapshot?.peaks?.maxOf { it.maxOrNull() ?: 0 } ?: 0
    peakLimitMs = (ceil(maxUs / 25_000.0).toInt() * 25).coerceIn(50, 250)
    scale = context.getString(R.string.frame_diag_scale, peakLimitMs)
    axis = context.getString(R.string.frame_diag_axis, (snapshot?.windowUs ?: 8_000_000) / 1_000_000)
    lastValues = names.mapIndexed { index, name ->
      val value = snapshot?.peaks?.get(index)?.lastOrNull { it > 0 }
      if (value == null) context.getString(R.string.frame_diag_unavailable, name)
      else context.getString(R.string.frame_diag_value, name, value / 1000.0)
    }
    val latest = snapshot?.incidents?.lastOrNull()
    footer = when {
      latest != null -> context.getString(R.string.frame_diag_incident, latest.durationUs / 1000.0,
        context.getString(latest.cause.label))
      snapshot?.hasSamples == true -> context.getString(R.string.frame_diag_no_incidents)
      else -> context.getString(R.string.frame_diag_waiting)
    }
    val fg = snapshot?.generation
    generationCounts = fg?.let {
      val shown = it.shown?.total?.toString() ?: context.getString(R.string.fg_diag_dash)
      context.getString(R.string.fg_diag_counts, it.queued.originals, it.queued.generated, shown)
    }.orEmpty()
    generationStatus = fg?.let {
      val state = context.getString(it.state.label)
      if (it.gpuSamples > 0) context.getString(R.string.fg_diag_cost, state, it.gpuMeanUs / 1000.0)
      else state
    }.orEmpty()
    contentDescription = (listOf(context.getString(R.string.frame_diag_title)) + lastValues +
      listOf(footer, generationCounts, generationStatus)).filter { it.isNotBlank() }.joinToString(". ")
    invalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val d = density
    val left = 8 * d
    val right = width - left
    if (right <= left) return
    val gap = maxOf(14 * d, text.textSize * 1.15f)
    val fgLines = if (BuildConfig.FRAME_GENERATION_AVAILABLE) 2 else 0
    val top = gap * (1 + fgLines) + 3 * d
    val bottom = height - 2 * gap - 5 * d
    val row = (bottom - top) / names.size
    if (row <= 0) return
    val labelWidth = min(95 * d, (right - left) * .44f)
    val plotLeft = left + labelWidth
    text.color = Color.WHITE
    label(canvas, scale, left, gap, right - left)
    if (fgLines > 0) {
      label(canvas, generationCounts, left, 2 * gap, right - left)
      label(canvas, generationStatus, left, 3 * gap, right - left)
    }
    for (lane in names.indices) {
      val rowTop = top + row * lane
      val base = rowTop + row - 4 * d
      text.color = colors[lane]
      label(canvas, lastValues.getOrElse(lane) { names[lane] }, left, rowTop + row * .68f, labelWidth - 3 * d)
      strokes.color = 0x507d9a86
      strokes.strokeWidth = d
      canvas.drawLine(plotLeft, base, right, base, strokes)
      val samples = sample?.peaks?.get(lane) ?: continue
      strokes.color = colors[lane]
      strokes.strokeWidth = 1.35f * d
      var previousX = 0f
      var previousY = 0f
      var connected = false
      for (index in samples.indices) {
        val value = samples[index]
        if (value == 0) {
          connected = false
          continue
        }
        val x = plotLeft + (right - plotLeft) * (index + .5f) / samples.size
        val fraction = min(1f, value / (peakLimitMs * 1000f))
        val y = base - fraction * (row - 6 * d)
        if (connected) canvas.drawLine(previousX, previousY, x, y, strokes)
        else canvas.drawPoint(x, y, strokes)
        previousX = x
        previousY = y
        connected = true
      }
    }
    sample?.let { current ->
      strokes.color = colors[2]
      for (inc in current.incidents) {
        val x = right - (right - plotLeft) * inc.ageUs / current.windowUs
        canvas.drawCircle(x, bottom + 2 * d, 1.8f * d, strokes)
      }
    }
    text.color = Color.WHITE
    label(canvas, axis, plotLeft, bottom + gap, right - plotLeft)
    label(canvas, footer, left, height - 5 * d, right - left)
  }

  private fun label(canvas: Canvas, value: String, x: Float, y: Float, width: Float) {
    if (width <= 0f) return
    canvas.drawText(TextUtils.ellipsize(value, text, width, TextUtils.TruncateAt.END).toString(), x, y, text)
  }

  companion object {
    fun heightDp(context: Context): Int =
      ((if (BuildConfig.FRAME_GENERATION_AVAILABLE) 182 else 148) *
        maxOf(1f, context.resources.configuration.fontScale)).roundToInt()
  }
}
