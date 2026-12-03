package com.rfandango.haku_x.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.RacingSteering
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** The racing overlay uses thin illuminated plates so the road stays visible. */
internal class RacingControlPainter(context: Context) {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    strokeJoin = Paint.Join.ROUND
    strokeCap = Paint.Cap.ROUND
  }
  private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = Paint.Align.CENTER
    typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    color = 0xffeffaff.toInt()
  }
  private val path = Path()
  private val labels = mapOf(
    ControlId.RIGHT_TRIGGER to context.getString(R.string.game_racing_accelerate).uppercase(),
    ControlId.LEFT_TRIGGER to context.getString(R.string.game_racing_brake_reverse),
    ControlId.A to context.getString(R.string.game_racing_boost),
    ControlId.B to context.getString(R.string.game_racing_crashbreaker),
    ControlId.X to context.getString(R.string.game_racing_look_back),
    ControlId.Y to context.getString(R.string.game_racing_change_view),
  )
  private val leftLabel = context.getString(R.string.game_racing_left)
  private val rightLabel = context.getString(R.string.game_racing_right)

  fun draw(c: Canvas, s: ControlSpec, pressed: Boolean, steer: Float, steering: RacingSteering, dpad: Int,
    burnoutLabels: Boolean, xboxLabel: String?): Boolean {
    if (s.id == ControlId.LEFT_STICK) {
      if (steering == RacingSteering.ARROWS) {
        arrow(c, s, -1, steer < 0f, leftLabel)
        arrow(c, s, 1, steer > 0f, rightLabel)
      } else {
        wheel(c, s, pressed, steer)
      }
      return true
    }
    val size = plates[s.id] ?: return false
    val accent = when (s.id) {
      ControlId.LEFT_TRIGGER -> ORANGE
      ControlId.A -> VIOLET
      else -> BLUE
    }
    c.save()
    c.translate(s.cx, s.cy)
    val r = s.radius
    plate(c, size.halfWidth * r, size.halfHeight * r, accent, pressed)
    when (s.id) {
      ControlId.DPAD -> directionPad(c, r, dpad)
      ControlId.BACK, ControlId.START -> label(c, xboxLabel ?: s.id.label, 0f, r * .42f, size.halfWidth * r * 1.65f)
      ControlId.MENU -> {
        stroke(BLUE, r * .12f)
        c.drawLine(-r * .16f, -r * .34f, -r * .16f, r * .34f, paint)
        c.drawLine(r * .16f, -r * .34f, r * .16f, r * .34f, paint)
      }
      else -> {
        if (s.id.kind == ControlKind.FACE && !burnoutLabels) {
          label(c, xboxLabel ?: s.id.label, 0f, r * .56f, size.halfWidth * r * 1.65f)
          c.restore()
          return true
        }
        c.save()
        val brakeWithReverse = s.id == ControlId.LEFT_TRIGGER && burnoutLabels
        c.translate(0f, -size.halfHeight * r * (if (brakeWithReverse) .33f else .25f))
        symbol(c, s.id, r * size.halfHeight, accent)
        c.restore()
        val name = labels.getValue(s.id)
        val labelWidth = size.halfWidth * r * 1.76f
        if (brakeWithReverse) {
          label(c, name.substringBefore('\n'), r * .48f, r * .24f, labelWidth)
          label(c, name.substringAfter('\n'), r * .71f, r * .24f, labelWidth)
        } else {
          label(c, name.substringBefore('\n').trimEnd(' ', '/'), r * size.halfHeight * .56f, r * .29f, labelWidth)
        }
        if (s.id.kind == ControlKind.FACE) {
          label(c, xboxLabel ?: s.id.label, -size.halfHeight * r * .61f, r * .22f, r * .53f,
            x = size.halfWidth * r * .69f)
        }
      }
    }
    c.restore()
    return true
  }

  private fun plate(c: Canvas, w: Float, h: Float, color: Int, pressed: Boolean) {
    val unit = minOf(w, h)
    val cut = unit * .30f
    outline(w, h, cut)
    paint.style = Paint.Style.FILL
    paint.color = if (pressed) tint(color, 120) else 0x7d071019
    c.drawPath(path, paint)
    stroke(tint(color, 78), unit * .11f)
    c.drawPath(path, paint)
    stroke(color, unit * .038f)
    c.drawPath(path, paint)
    val inset = unit * .085f
    outline(w - inset, h - inset, cut * .88f)
    stroke(tint(ICE, 136), unit * .013f)
    c.drawPath(path, paint)
    stroke(color, unit * .063f)
    polyline(c, -w, -h + cut * 1.46f, -w, -h + cut, -w + cut, -h, -w + cut * 2.45f, -h)
  }

  private fun outline(w: Float, h: Float, cut: Float) {
    path.reset()
    path.moveTo(-w + cut, -h)
    path.lineTo(w - cut, -h)
    path.lineTo(w, -h + cut)
    path.lineTo(w, h - cut)
    path.lineTo(w - cut, h)
    path.lineTo(-w + cut, h)
    path.lineTo(-w, h - cut)
    path.lineTo(-w, -h + cut)
    path.close()
  }

  private fun arrow(c: Canvas, s: ControlSpec, direction: Int, pressed: Boolean, name: String) {
    c.save()
    c.translate(s.cx + direction * s.radius * ARROW_OFFSET, s.cy)
    val r = s.radius
    plate(c, r * ARROW_WIDTH, r * ARROW_HEIGHT, BLUE, pressed)
    stroke(tint(BLUE, 83), r * .040f)
    arrowGlyph(c, direction, r)
    stroke(ICE, r * .014f)
    arrowGlyph(c, direction, r)
    label(c, name, r * .30f, r * .14f, r * .77f)
    c.restore()
  }

  private fun arrowGlyph(c: Canvas, direction: Int, r: Float) {
    val x = direction * r
    polyline(c, -.104f * x, -.28f * r, -.032f * x, -.28f * r, .104f * x, -.10f * r,
      -.032f * x, .08f * r, -.104f * x, .08f * r, .030f * x, -.10f * r, -.104f * x, -.28f * r)
  }

  private fun wheel(c: Canvas, s: ControlSpec, pressed: Boolean, steer: Float) {
    c.save()
    c.translate(s.cx, s.cy)
    val r = s.radius * WHEEL_RADIUS
    plate(c, r, r, BLUE, pressed)
    c.rotate(steer * 65f)
    stroke(tint(BLUE, 108), r * .11f)
    c.drawCircle(0f, 0f, r * .66f, paint)
    stroke(ICE, r * .029f)
    c.drawCircle(0f, 0f, r * .66f, paint)
    c.drawCircle(0f, 0f, r * .16f, paint)
    c.drawLine(-r * .64f, -r * .04f, -r * .16f, 0f, paint)
    c.drawLine(r * .16f, 0f, r * .64f, -r * .04f, paint)
    c.drawLine(0f, r * .16f, 0f, r * .64f, paint)
    stroke(BLUE, r * .07f)
    c.drawLine(-r * .08f, -r * .65f, r * .08f, -r * .65f, paint)
    c.restore()
  }

  private fun symbol(c: Canvas, id: ControlId, r: Float, accent: Int) {
    stroke(tint(accent, 89), r * .10f)
    glyph(c, id, r)
    stroke(if (id == ControlId.LEFT_TRIGGER) 0xffffa16e.toInt() else ICE, r * .037f)
    glyph(c, id, r)
  }

  private fun glyph(c: Canvas, id: ControlId, r: Float) {
    when (id) {
      ControlId.RIGHT_TRIGGER -> {
        for (y in listOf(-.24f, -.01f, .22f)) {
          polyline(c, -r * .36f, (y + .12f) * r, 0f, (y - .16f) * r, r * .36f, (y + .12f) * r)
        }
      }
      ControlId.LEFT_TRIGGER -> {
        c.drawRoundRect(-r * .32f, -r * .39f, r * .32f, r * .39f, r * .07f, r * .07f, paint)
        for (line in -1..1) {
          val y = line * r * .18f
          c.drawLine(-r * .19f, y, r * .19f, y, paint)
        }
      }
      ControlId.A -> polyline(c, r * .10f, -r * .44f, -r * .28f, r * .04f, -r * .02f, r * .04f,
        -r * .11f, r * .43f, r * .29f, -r * .08f, r * .03f, -r * .08f, r * .10f, -r * .44f)
      ControlId.B -> {
        c.drawCircle(0f, 0f, r * .32f, paint)
        c.drawLine(0f, -r * .17f, 0f, r * .05f, paint)
        c.drawPoint(0f, r * .17f, paint)
      }
      ControlId.X -> {
        polyline(c, r * .34f, 0f, -r * .33f, 0f, -r * .06f, -r * .26f)
        c.drawLine(-r * .33f, 0f, -r * .06f, r * .26f, paint)
      }
      ControlId.Y -> {
        c.drawRoundRect(-r * .38f, -r * .22f, r * .38f, r * .27f, r * .05f, r * .05f, paint)
        polyline(c, -r * .22f, -r * .22f, -r * .13f, -r * .33f, r * .13f, -r * .33f, r * .22f, -r * .22f)
        c.drawCircle(0f, r * .025f, r * .14f, paint)
      }
      else -> Unit
    }
  }

  private fun directionPad(c: Canvas, r: Float, dpad: Int) {
    stroke(if (dpad == 0) ICE else BLUE, r * .075f)
    c.drawLine(-r * .43f, 0f, r * .43f, 0f, paint)
    c.drawLine(0f, -r * .43f, 0f, r * .43f, paint)
  }

  private fun label(c: Canvas, name: String, y: Float, size: Float, width: Float, x: Float = 0f) {
    text.textSize = size
    val measured = text.measureText(name)
    if (measured > width) text.textSize = size * width / measured
    c.drawText(name, x, y - (text.ascent() + text.descent()) / 2f, text)
  }

  private fun stroke(color: Int, width: Float) {
    paint.style = Paint.Style.STROKE
    paint.color = color
    paint.strokeWidth = width
  }

  private fun polyline(c: Canvas, vararg points: Float) {
    path.reset()
    path.moveTo(points[0], points[1])
    for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
    c.drawPath(path, paint)
  }

  private data class Plate(val halfWidth: Float, val halfHeight: Float)

  companion object {
    private val BLUE = 0xff53caff.toInt()
    private val ICE = 0xffbbecff.toInt()
    private val ORANGE = 0xffff933c.toInt()
    private val VIOLET = 0xffad91ff.toInt()
    internal const val WHEEL_RADIUS = .62f
    private const val ARROW_OFFSET = .52f
    private const val ARROW_WIDTH = .46f
    private const val ARROW_HEIGHT = .49f
    private val plates = mapOf(
      ControlId.RIGHT_TRIGGER to Plate(1f, 1f),
      ControlId.LEFT_TRIGGER to Plate(1f, 1f),
      ControlId.A to Plate(1f, .88f),
      ControlId.B to Plate(1.05f, .86f),
      ControlId.X to Plate(1.19f, .79f),
      ControlId.Y to Plate(1.19f, .79f),
      ControlId.DPAD to Plate(.91f, .91f),
      ControlId.MENU to Plate(.91f, .91f),
      ControlId.BACK to Plate(1.18f, .62f),
      ControlId.START to Plate(1.18f, .62f),
    )

    fun hitScore(s: ControlSpec, x: Float, y: Float, steering: RacingSteering): Float {
      val dx = abs(x - s.cx) / s.radius
      val dy = abs(y - s.cy) / s.radius
      if (s.id == ControlId.LEFT_STICK) {
        return if (steering == RacingSteering.ARROWS) {
          max(abs(dx - ARROW_OFFSET) / ARROW_WIDTH, dy / ARROW_HEIGHT)
        } else {
          max(dx, dy) / WHEEL_RADIUS
        }
      }
      val size = plates[s.id] ?: return hypot(dx, dy) / ControlPainter.reach(s.id.kind)
      return max(dx / size.halfWidth, dy / size.halfHeight)
    }

    private fun tint(color: Int, alpha: Int) = (color and 0x00ffffff) or (alpha shl 24)
  }
}
