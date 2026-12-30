package com.rfandango.haku_x

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.RequiresApi
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.data.RacingBindings
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.input.SwipeLook
import com.rfandango.haku_x.input.TouchButtonState
import com.rfandango.haku_x.data.TouchLookConfig
import com.rfandango.haku_x.data.ExperienceOptions
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.MenuPolicy
import com.rfandango.haku_x.input.DoubleTapDetector
import com.rfandango.haku_x.input.TouchLookEngine
import com.rfandango.haku_x.input.Turbo
import com.rfandango.haku_x.overlay.ControlId
import com.rfandango.haku_x.overlay.ControlKind
import com.rfandango.haku_x.overlay.ControlPainter
import com.rfandango.haku_x.overlay.RacingControlPainter
import com.rfandango.haku_x.overlay.ControlSpec
import com.rfandango.haku_x.overlay.OverlayLayout
import com.rfandango.haku_x.overlay.OverlayStore
import com.rfandango.haku_x.overlay.OverlayEditSession
import com.rfandango.haku_x.overlay.TouchMacros
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The on-screen controller, drawn like the original Xbox controller, each
 * control where and as large as the user put it (OverlayStore).
 *
 * Playing, touches drive the controls (ControllerListener). Editing, a
 * control is dragged to move it and resized by its corner handle or a pinch;
 * the editor bar (OverlayEditorBar) sizes, hides and resets, and saves.
 */
class OnScreenController @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
  private var profile: TouchControlProfile = TouchControlProfile.CLASSIC,
  private var racingSteering: RacingSteering = RacingSteering.WHEEL,
) : View(context, attrs, defStyleAttr) {

  enum class Button(val label: String) {
    A("A"), B("B"), X("X"), Y("Y"),
    DPAD_UP("D-pad ↑"), DPAD_DOWN("D-pad ↓"), DPAD_LEFT("D-pad ←"), DPAD_RIGHT("D-pad →"),
    LEFT_TRIGGER("LT"), RIGHT_TRIGGER("RT"),
    START("START"), BACK("BACK"),
    LEFT_STICK_BUTTON("L3"), RIGHT_STICK_BUTTON("R3"),
    BLACK("Black"), WHITE("White"),
    LEFT_STICK_UP("LS ↑"), LEFT_STICK_DOWN("LS ↓"),
    RIGHT_STICK_UP("RS ↑"), RIGHT_STICK_DOWN("RS ↓"),
  }

  enum class Stick { LEFT, RIGHT }

  interface ControllerListener {
    fun onButtonsChanged(pressed: Set<Button>)
    fun onStickMoved(stick: Stick, x: Float, y: Float)
  }

  /** The jewel was tapped. */
  var onMenuButtonTapped: (() -> Unit)? = null
  var onQuickStateTapped: ((ControlId) -> Unit)? = null
  var onVisibilityToggleTapped: (() -> Unit)? = null
  /** Editing: the selected control changed (null: none). */
  var onSelectionChanged: ((ControlId?) -> Unit)? = null
  /** Editing: a size, visibility or the opacity changed. */
  var onLayoutChanged: (() -> Unit)? = null
  /**
   * Playing: whether the controls may redraw now, wanted since the given
   * uptime (ms); else they look as they did a while longer, the input already
   * sent (OverlayPacer). Null: at once.
   */
  var drawGate: ((Long) -> Boolean)? = null

  private var listener: ControllerListener? = null
  private var racingBindings = RacingBindings.DEFAULT
  private var burnoutRacingLabels = false
  private val touchButtons = TouchButtonState { listener?.onButtonsChanged(it) }
  private val painter = ControlPainter()
  private val racingPainter by lazy { RacingControlPainter(context) }
  private var layout: OverlayLayout? = null
  private var defaults: OverlayLayout? = null
  private val density = resources.displayMetrics.density

  // ---------------------------------------------------------------- playing
  private val held = HashMap<ControlId, Int>()          /* button controls: the pointer holding each */
  private val stickPointer = intArrayOf(-1, -1)
  private val stickPos = arrayOf(PointF(), PointF())
  private var dpadPointer = -1
  private var dpadBits = 0
  private var menuPointer = -1
  private var menuPressed = false
  private val menuDown = PointF()
  private val menuTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
  private var lookPointer = -1
  private var aimPointer = -1
  private val swipeLook = SwipeLook { x, y -> listener?.onStickMoved(Stick.RIGHT, x, y) }
  private val idleLook = Runnable(swipeLook::idle)
  private val shooterActive get() = profile == TouchControlProfile.SHOOTER && !minimal && !lookOn
  private val racing get() = profile == TouchControlProfile.RACING

  /** Only enabled utility controls remain when the user hides the game controls. */
  var minimal = false
    set(value) {
      if (field != value) {
        field = value
        resetAllInputs()
      }
    }

  /**
   * Swipe to look (TouchLookEngine): a finger dragged over the screen, away from
   * the controls, turns the camera as the right stick would. It takes the place
   * of the on-screen right stick and, where it works, of the swipe up that opens
   * the menu (the jewel and back still do). Playing only: not while the controls
   * are hidden (a gamepad is attached) or edited.
   */
  var touchLook = TouchLookConfig()
    set(value) {
      if (field != value) {
        // only the look's switch changed (the T button, or the menu): nothing held is let go
        val onlySwitch = field.copy(enabled = value.enabled) == value
        field = value
        if (onlySwitch) {
          releaseLook()
          lookPointer = -1
          releaseStick(1)
          lookEnabledNow = value.enabled
          if (!lookOn) stopLook()
          invalidate()
        } else {
          resetAllInputs() // lets go of everything held, by the mapping it was pressed with
          lookEnabledNow = value.enabled
          rebuildSources()
          tapDetector.gapMs = value.tapMs.toLong()
        }
      }
    }

  /** The T button switched the look (true: on): the game keeps that as its setting, as the menu does. */
  var onLookSwitched: ((Boolean) -> Unit)? = null

  /** Which game's own layout is loaded and kept (null: the app's, as the settings' editor does). */
  var layoutKey: String? = null

  /** Swipe to look is switched on: the config's, until the T button changes it while playing. */
  private var lookEnabledNow = false

  /** Swipe to look is in use now. */
  private val lookOn get() = lookEnabledNow && !minimal && !editing && !racing

  /** The left stick appears where a finger comes down on the left half, and goes when it lifts. */
  private val dynStickOn
    get() = touchLook.dynamicStick && touchLook.area == TouchLookConfig.AREA_RIGHT && !minimal && !editing && !racing &&
      layout?.get(ControlId.LEFT_STICK)?.visible == true

  /** Whether a finger put down at x turns the camera. */
  private fun inLookArea(x: Float) = touchLook.area == TouchLookConfig.AREA_ALL || x >= width / 2f

  private val menuTouches = MenuTouches(this, { x, y -> hit(x, y) == null }, ::freeGestureArea) { onMenuButtonTapped?.invoke() }
  private var menuScale = 1f
  private var menuOpacity: Float? = null
  private val menuSpec = ControlSpec(ControlId.MENU, 0f, 0f, 1f)

  internal fun configureMenu(options: ExperienceOptions, display: MenuPolicy.Display) {
    menuScale = options[ExperienceSetting.MENU_SIZE] / 100f
    menuOpacity = options.values[ExperienceSetting.MENU_OPACITY]?.let { it / 100f }
    menuTouches.configure(display, MenuPolicy.seconds[options[ExperienceSetting.MENU_TIMEOUT]],
      options.enabled(ExperienceSetting.MENU_GESTURE))
    invalidate()
  }

  private fun freeGestureArea(x: Float, y: Float): Boolean =
    minimal || !((dynStickOn && x < width / 2f) ||
      (lookOn && inLookArea(x)) || (shooterActive && x >= width / 2f) ||
      sourceButtons[TouchLookConfig.TAP_LEFT + (if (x < width / 2f) 0 else 1)].isNotEmpty())

  // Preserve editor geometry and use exactly the same bounds for painting and hit testing.
  private fun playSpec(s: ControlSpec): ControlSpec {
    if (editing || s.id != ControlId.MENU) return s
    val r = (s.radius * menuScale).coerceIn(1f, (minOf(width, height) / 2f).coerceAtLeast(1f))
    menuSpec.radius = r
    menuSpec.cx = s.cx.coerceIn(r, maxOf(r, width - r))
    menuSpec.cy = s.cy.coerceIn(r, maxOf(r, height - r))
    menuSpec.opacity = menuOpacity ?: s.opacity
    return menuSpec
  }

  override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
    super.onWindowFocusChanged(hasWindowFocus)
    if (hasWindowFocus && !editing) menuTouches.reset() else menuTouches.cancel()
  }

  private fun off(s: ControlSpec) = !s.visible || (s.id == ControlId.MENU && !menuTouches.visible) || (minimal && s.id != ControlId.VISIBILITY && s.id != ControlId.MENU) ||
    (lookOn && s.id == ControlId.RIGHT_STICK) ||
    (dynStickOn && !dynActive && s.id == ControlId.LEFT_STICK)


  // ---------------------------------------------------------------- editing
  private val editSession = OverlayEditSession()
  /** Editing the layout instead of playing: touches move and size the controls. */
  var editing = false
    set(value) {
      if (field == value) return
      if (value) layout?.let { editSession.begin(it) }
      else editSession.cancel()?.let { layout = it }
      field = value
      if (value) menuTouches.cancel() else menuTouches.reset()
      resetAllInputs()
      select(null)
      invalidate()
    }
  private var selected: ControlId? = null
  private var dragPointer = -1
  private var dragMode = Drag.NONE
  private val dragOffset = PointF()
  private var pinchStart = 0f
  private var pinchStartRadius = 0f

  private enum class Drag { NONE, MOVE, RESIZE, PINCH }

  private val editPaint = Paint(Paint.ANTI_ALIAS_FLAG)
  private val dash = DashPathEffect(floatArrayOf(10f * density, 6f * density), 0f)
  private val box = RectF()

  init {
    setBackgroundColor(Color.TRANSPARENT)
  }

  fun setControllerListener(listener: ControllerListener) {
    this.listener = listener
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    if (w == 0 || h == 0) return
    val current = layout
    if (current == null || oldw == 0 || oldh == 0) {
      layout = OverlayStore.load(context, w.toFloat(), h.toFloat(), profile, layoutKey)
    } else {
      releaseAll()
      // Keep (unsaved) edits through a size change: everything scales with the view.
      val sx = w.toFloat() / oldw
      val sy = h.toFloat() / oldh
      editSession.resized(sx, sy)
      for (s in current.controls.values) {
        s.cx *= sx
        s.cy *= sy
        s.radius *= sy
      }
    }
    defaults = OverlayStore.defaults(w.toFloat(), h.toFloat(), profile)
    if (editing) layout?.let { editSession.begin(it) }
    onLayoutChanged?.invoke()
  }

  // =========================================================== drawing

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val l = layout ?: return
    if (editing) {
      drawEditBackdrop(canvas)
    }
    val cached = !editing && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && canvas.isHardwareAccelerated
    for (listed in l.controls.values) {
      if (!editing && off(listed)) {
        continue
      }
      // the dynamic left stick is drawn where the finger came down
      val s = if (!editing && listed.id == ControlId.LEFT_STICK && dynActive) dynamicSpec(listed) else playSpec(listed)
      // Each control at its own opacity; editing, a hidden one stays faint
      // where it is, so it can be selected and shown again.
      val opacity = if (editing) max(0.25f, if (s.visible) s.opacity else 0f) else s.opacity
      if (cached) {
        drawCached(canvas, s, opacity)
        continue
      }
      val b = s.radius * ControlPainter.reach(s.id.kind) * 1.3f
      canvas.saveLayerAlpha(s.cx - b, s.cy - b, s.cx + b, s.cy + b, (opacity * 255).roundToInt())
      drawControl(canvas, s)
      canvas.restore()
    }
    if (editing) {
      val sel = selected
      if (sel != null) {
        drawSelection(canvas, l[sel])
      } else if (onSelectionChanged == null) {
        editPaint.style = Paint.Style.FILL
        editPaint.textSize = 15f * density
        editPaint.textAlign = Paint.Align.CENTER
        editPaint.color = Color.argb(220, 255, 255, 255)
        editPaint.setShadowLayer(3f * density, 0f, 1f * density, Color.BLACK)
        canvas.drawText(hint, width / 2f, height * 0.42f, editPaint)
        editPaint.clearShadowLayer()
      }
    }
  }

  private val hint by lazy { context.getString(R.string.overlay_editor_hint) }

  /*
   * Playing: each control in its own display list and GPU layer, recorded
   * again only when it looks different (its state, its place), its opacity
   * applied as the layer is composited. Drawn whole at every touch event,
   * each through an offscreen layer with its gradients made anew, the
   * controls took the Galaxy Tab S9's render thread ~80% of a core while a
   * stick was held.
   */
  private data class Look(
    val cx: Float, val cy: Float, val r: Float,
    val pressed: Boolean, val kx: Float, val ky: Float, val dpad: Int, val lit: Boolean,
  )

  private val nodes = HashMap<ControlId, RenderNode>()
  private val looks = HashMap<ControlId, Look>()

  private fun look(s: ControlSpec): Look = when (s.id.kind) {
    ControlKind.STICK -> {
      val i = stickIndex(s.id)
      Look(s.cx, s.cy, s.radius, stickPointer[i] != -1, stickPos[i].x, stickPos[i].y, 0, false)
    }
    ControlKind.DPAD -> shownDpad().let { Look(s.cx, s.cy, s.radius, it != 0, 0f, 0f, it, false) }
    ControlKind.MENU -> Look(s.cx, s.cy, s.radius, menuPressed, 0f, 0f, 0, false)
    ControlKind.VISIBILITY -> Look(s.cx, s.cy, s.radius, s.id in held, 0f, 0f, if (minimal) 1 else 0, false)
    else -> Look(s.cx, s.cy, s.radius, shownPressed(s), 0f, 0f, 0, s.id == ControlId.TOUCH_LOOK && lookOn)
  }

  private fun shownDpad(): Int =
    DPAD_BUTTONS.fold(dpadBits) { bits, (bit, button) ->
      if (touchButtons.isLatched(mapped(button))) bits or bit else bits
    }

  private fun shownPressed(s: ControlSpec): Boolean {
    if (s.id in held) return true
    if (s.id.kind == ControlKind.MACRO) {
      val toggled = s.macroButtons.intersect(toggleButtons())
      return toggled.isNotEmpty() && toggled.all(touchButtons::isLatched)
    }
    return buttonOf(s.id)?.let { touchButtons.isLatched(mapped(it)) } == true
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun drawCached(canvas: Canvas, s: ControlSpec, opacity: Float) {
    val node = nodes.getOrPut(s.id) { RenderNode(s.id.name).apply { setUseCompositingLayer(true, null) } }
    val look = look(s)
    if (looks[s.id] != look || !node.hasDisplayList()) {
      looks[s.id] = look
      val b = s.radius * ControlPainter.reach(s.id.kind) * 1.3f
      val left = floor(s.cx - b).toInt()
      val top = floor(s.cy - b).toInt()
      node.setPosition(left, top, ceil(s.cx + b).toInt(), ceil(s.cy + b).toInt())
      val c = node.beginRecording()
      c.translate(-left.toFloat(), -top.toFloat())
      drawControl(c, s)
      node.endRecording()
    }
    node.setAlpha(opacity)
    canvas.drawRenderNode(node)
  }

  /* What the controls show while playing: a touch that changes none of it draws nothing. */
  private fun shown(): Int {
    var h = held.keys.hashCode()
    h = 31 * h + touchButtons.latchHash
    h = 31 * h + dpadBits
    h = 31 * h + if (menuPressed) 1 else 0
    for (i in 0..1) {
      h = 31 * h + if (stickPointer[i] != -1) 1 else 0
      h = 31 * h + stickPos[i].x.toRawBits()
      h = 31 * h + stickPos[i].y.toRawBits()
    }
    h = 31 * h + if (lookOn) 1 else 0
    h = 31 * h + if (dynActive) 1 else 0
    h = 31 * h + dynCx.toRawBits()
    h = 31 * h + dynCy.toRawBits()
    return h
  }

  private fun drawControl(canvas: Canvas, s: ControlSpec) {
    if (racing) {
      val state = look(s)
      val mapped = buttonOf(s.id)?.let { racingBindings[it].label }
      if (racingPainter.draw(canvas, s, state.pressed, stickPos[0].x, racingSteering, shownDpad(),
          burnoutRacingLabels, mapped)) return
    }
    when (s.id.kind) {
      ControlKind.STICK -> {
        val i = stickIndex(s.id)
        painter.draw(canvas, s, stickPointer[i] != -1, stickPos[i].x, stickPos[i].y)
      }
      ControlKind.DPAD -> shownDpad().let { painter.draw(canvas, s, it != 0, dpad = it) }
      ControlKind.MENU -> painter.draw(canvas, s, menuPressed)
      ControlKind.VISIBILITY -> painter.draw(canvas, s, s.id in held, controlsHidden = minimal)
      else -> painter.draw(canvas, s, shownPressed(s), lit = s.id == ControlId.TOUCH_LOOK && lookOn)
    }
  }

  private fun drawEditBackdrop(canvas: Canvas) {
    canvas.drawColor(Color.argb(110, 0, 0, 0))
    editPaint.style = Paint.Style.STROKE
    editPaint.pathEffect = null
    editPaint.strokeWidth = 1f
    editPaint.color = Color.argb(30, 255, 255, 255)
    val step = height / 10f
    var x = width / 2f % step
    while (x < width) {
      canvas.drawLine(x, 0f, x, height.toFloat(), editPaint)
      x += step
    }
    var y = step
    while (y < height) {
      canvas.drawLine(0f, y, width.toFloat(), y, editPaint)
      y += step
    }
  }

  private fun drawSelection(canvas: Canvas, s: ControlSpec) {
    val b = s.radius * ControlPainter.reach(s.id.kind)
    box.set(s.cx - b, s.cy - b, s.cx + b, s.cy + b)
    editPaint.style = Paint.Style.STROKE
    editPaint.strokeWidth = 2f * density
    editPaint.pathEffect = dash
    editPaint.color = ACCENT
    canvas.drawRoundRect(box, 8f * density, 8f * density, editPaint)
    editPaint.pathEffect = null

    // The resize handle on the bottom-right corner, with a diagonal double arrow.
    val hr = handleRadius()
    editPaint.style = Paint.Style.FILL
    editPaint.color = ACCENT
    canvas.drawCircle(box.right, box.bottom, hr, editPaint)
    editPaint.style = Paint.Style.STROKE
    editPaint.strokeWidth = 2f * density
    editPaint.color = Color.WHITE
    canvas.drawCircle(box.right, box.bottom, hr, editPaint)
    val a = hr * 0.45f
    val hx = box.right
    val hy = box.bottom
    canvas.drawLine(hx - a, hy - a, hx + a, hy + a, editPaint)
    canvas.drawLine(hx + a, hy + a, hx + a * 0.1f, hy + a, editPaint)
    canvas.drawLine(hx + a, hy + a, hx + a, hy + a * 0.1f, editPaint)
    canvas.drawLine(hx - a, hy - a, hx - a * 0.1f, hy - a, editPaint)
    canvas.drawLine(hx - a, hy - a, hx - a, hy - a * 0.1f, editPaint)

    editPaint.style = Paint.Style.FILL
    editPaint.textSize = 14f * density
    editPaint.textAlign = Paint.Align.CENTER
    editPaint.color = Color.WHITE
    editPaint.setShadowLayer(3f * density, 0f, 1f * density, Color.BLACK)
    val name = when {
      s.id.kind == ControlKind.MACRO -> TouchMacros.label(s.macroButtons)
      s.id == ControlId.VISIBILITY -> context.getString(R.string.overlay_control_visibility)
      racing && s.id == ControlId.LEFT_STICK ->
        context.getString(if (racingSteering == RacingSteering.ARROWS) R.string.game_racing_arrows else R.string.game_racing_wheel)
      racing && s.id == ControlId.LEFT_TRIGGER -> context.getString(R.string.game_racing_brake)
      racing && s.id == ControlId.RIGHT_TRIGGER -> context.getString(R.string.game_racing_accelerate)
      else -> s.id.title
    }
    val title = if (s.visible) name else "$name (hidden)"
    val ty = if (box.top - 8f * density > 20f * density) box.top - 8f * density else box.bottom + 22f * density
    canvas.drawText(title, s.cx, ty, editPaint)
    editPaint.clearShadowLayer()
  }

  private fun handleRadius() = max(14f * density, height * 0.03f)

  // =========================================================== touches

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (layout == null) return false
    if (editing) {
      editTouch(event)
      invalidate()
    } else {
      val before = shown()
      playTouch(event)
      menuTouches.observe(event)
      if (shown() != before) {
        redrawWanted()
      }
    }
    return true
  }

  /* Playing: a look changed, drawn once the gate lets it (drawGate), tried
   * again each display frame till then. */
  private var wantedSince = 0L

  private fun redrawWanted() {
    if (wantedSince == 0L) {
      wantedSince = SystemClock.uptimeMillis()
    }
    tryRedraw()
  }

  private val retryRedraw = Runnable { tryRedraw() }

  private fun tryRedraw() {
    if (wantedSince == 0L) {
      return
    }
    removeCallbacks(retryRedraw)
    if (drawGate?.invoke(wantedSince) == false) {
      postOnAnimation(retryRedraw)
      return
    }
    wantedSince = 0L
    invalidate()
  }

  // ---------------------------------------------------------------- playing

  private fun playTouch(event: MotionEvent) {
    if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
      releaseAll()
      return
    }
    val index = event.actionIndex
    val pointer = event.getPointerId(index)
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
        val x = event.getX(index)
        val y = event.getY(index)
        // each move as the panel reports it, not batched to the display's frames: the look needs their times
        if (lookOn) requestUnbufferedDispatch(event)
        touchDown(event, index, pointer, x, y)
      }
      MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
        val id = event.getPointerId(i)
        tapDetector.move(id, event.getX(i), event.getY(i))
        if (id == enhancedLookPointer) {
          lookMove(event, i)
        } else if (id == menuPointer) {
          for (history in 0 until event.historySize) {
            trackMenuPress(event.getHistoricalX(i, history), event.getHistoricalY(i, history))
          }
          trackMenuPress(event.getX(i), event.getY(i))
        } else {
          move(event.getX(i), event.getY(i), id, event.eventTime)
        }
      }
      MotionEvent.ACTION_POINTER_UP -> {
        tapDetector.up(pointer, event.eventTime)
        up(pointer, event.getX(index), event.getY(index))
      }
      MotionEvent.ACTION_UP -> {
        tapDetector.up(pointer, event.eventTime)
        up(pointer, event.getX(index), event.getY(index))
        releaseAll(clearLatched = false, keepLook = true)
      }
    }
  }

  /** The control a touch at (x, y) lands on: the nearest in reach, by the share of its reach. */
  private fun hit(x: Float, y: Float): ControlId? {
    val l = layout ?: return null
    var best: ControlId? = null
    var bestScore = Float.MAX_VALUE
    for (listed in l.controls.values) {
      if (off(listed)) continue
      val s = playSpec(listed)
      if (s.id == ControlId.LEFT_STICK && dynStickOn) continue // it is only where a finger put it
      val score = when {
        s.id.kind == ControlKind.MACRO -> max(abs(x - s.cx) / 1.65f, abs(y - s.cy) / .83f) / s.radius
        racing -> RacingControlPainter.hitScore(s, x, y, racingSteering)
        else -> hypot(x - s.cx, y - s.cy) / (s.radius * ControlPainter.reach(s.id.kind))
      }
      if (score <= 1f && score < bestScore) {
        best = s.id
        bestScore = score
      }
    }
    return best
  }

  private fun down(x: Float, y: Float, pointer: Int, time: Long) {
    val id = hit(x, y)
    if (id == null) {
      if (shooterActive && x >= width / 2f && lookPointer == -1 && stickPointer[1] == -1) {
        lookPointer = pointer
        beginLook(pointer, x, y, time)
      }
      return
    }
    when (id.kind) {
      ControlKind.MENU -> if (menuPointer == -1) {
        menuPointer = pointer
        menuDown.set(x, y)
        menuPressed = true
      }
      ControlKind.STICK -> {
        val i = stickIndex(id)
        if (stickPointer[i] == -1 && (i == 0 || aimPointer == -1)) {
          stickPointer[i] = pointer
          moveStick(i, x, y)
        }
      }
      ControlKind.DPAD -> if (dpadPointer == -1) {
        dpadPointer = pointer
        moveDpad(x, y)
      }
      ControlKind.CUSTOM -> if (id == ControlId.TOUCH_LOOK) toggleLook() else if (id !in held) press(id, pointer)
      else -> if (id !in held) {
        press(id, pointer)
        if (shooterActive && id == ControlId.RIGHT_TRIGGER && lookPointer == -1 && stickPointer[1] == -1) {
          beginLook(pointer, x, y, time)
        }
      }
    }
  }

  private fun move(x: Float, y: Float, pointer: Int, time: Long) {
    val l = layout ?: return
    if (pointer == lookPointer) {
      moveLook(pointer, x, y, time)
      return
    }
    for (i in 0..1) {
      if (stickPointer[i] == pointer) {
        moveStick(i, x, y)
        return
      }
    }
    if (pointer == dpadPointer) {
      moveDpad(x, y)
      return
    }
    val id = held.entries.firstOrNull { it.value == pointer }?.key ?: return
    if (shooterActive && id == ControlId.RIGHT_TRIGGER) {
      if (lookPointer == -1 && stickPointer[1] == -1) moveLook(pointer, x, y, time)
      return // Keep firing until this finger lifts, even after it leaves the button.
    }
    if (id.kind == ControlKind.MACRO || (racing && id.kind == ControlKind.TRIGGER)) return
    val s = l[id]
    if (hypot(x - s.cx, y - s.cy) <= s.radius * ControlPainter.reach(id.kind)) {
      return
    }
    // Sliding off a button releases it; onto another free one presses that (A to B and so on).
    release(id)
    if (id.kind == ControlKind.QUICK_STATE || id.kind == ControlKind.VISIBILITY) return
    val next = hit(x, y) ?: return
    if ((shooterActive && next == ControlId.RIGHT_TRIGGER) || (racing && next.kind == ControlKind.TRIGGER)) return
    if (next.kind != ControlKind.STICK && next.kind != ControlKind.DPAD && next.kind != ControlKind.MENU &&
      next.kind != ControlKind.QUICK_STATE && next.kind != ControlKind.VISIBILITY && next.kind != ControlKind.MACRO &&
      next != ControlId.TOUCH_LOOK && next !in held
    ) {
      press(next, pointer, latchNew = false)
    }
  }

  private fun trackMenuPress(x: Float, y: Float) {
    menuPressed = menuPressed && hypot(x - menuDown.x, y - menuDown.y) <= menuTouchSlop
  }

  private fun up(pointer: Int, x: Float, y: Float) {
    if (pointer == lookPointer) lookPointer = -1
    if (pointer == aimPointer) releaseLook()
    if (pointer == enhancedLookPointer) {
      enhancedLookPointer = -1 // its last moves still play out (lookStep)
    }
    if (pointer == menuPointer) {
      trackMenuPress(x, y)
      val tapped = menuPressed && hit(x, y) == ControlId.MENU
      menuPressed = false
      menuPointer = -1
      if (tapped) onMenuButtonTapped?.invoke()
    }
    for (i in 0..1) {
      if (stickPointer[i] == pointer) {
        releaseStick(i)
      }
    }
    if (pointer == dpadPointer) {
      dpadPointer = -1
      setDpad(0)
    }
    for (side in 0..1) {
      if (tapPointer[side] == pointer) {
        tapPointer[side] = -1
        stopSource(TouchLookConfig.TAP_LEFT + side)
      }
    }
    val control = held.entries.firstOrNull { it.value == pointer }?.key ?: return
    release(control)
    if (control.kind == ControlKind.QUICK_STATE && hit(x, y) == control) {
      onQuickStateTapped?.invoke(control)
    }
    if (control.kind == ControlKind.VISIBILITY && hit(x, y) == control) {
      onVisibilityToggleTapped?.invoke()
    }
  }

  private fun releaseAll(clearLatched: Boolean = true, keepLook: Boolean = false) {
    if (!keepLook) {
      stopLook()
      tapDetector.cancel()
    }
    tapPointer.fill(-1)
    for (i in 0 until TouchLookConfig.SOURCES) stopSource(i)
    lookHandler.removeCallbacks(turboTick)
    turboRunning = false
    held.clear()
    dpadBits = 0
    if (clearLatched) touchButtons.clear() else touchButtons.clearTouches()
    lookPointer = -1
    if (aimPointer != -1) releaseLook()
    menuPressed = false
    menuPointer = -1
    for (i in 0..1) {
      if (stickPointer[i] != -1) releaseStick(i)
    }
    dpadPointer = -1
  }

  private fun beginLook(pointer: Int, x: Float, y: Float, time: Long) {
    removeCallbacks(idleLook)
    aimPointer = pointer
    swipeLook.begin(x, y, time)
  }

  private fun moveLook(pointer: Int, x: Float, y: Float, time: Long) {
    if (aimPointer != pointer) {
      beginLook(pointer, x, y, time)
    } else if (swipeLook.move(x, y, time, height)) {
      removeCallbacks(idleLook)
      postDelayed(idleLook, 36L)
    }
  }

  private fun releaseLook() {
    removeCallbacks(idleLook)
    aimPointer = -1
    swipeLook.idle()
  }

  fun resetAllInputs() {
    if (hasWindowFocus() && !editing) menuTouches.reset() else menuTouches.cancel()
    releaseAll()
    invalidate()
  }

  internal fun setTouchProfile(next: TouchControlProfile) {
    if (profile == next) return
    resetAllInputs()
    profile = next
    looks.clear()
    if (width > 0 && height > 0) {
      defaults = OverlayStore.defaults(width.toFloat(), height.toFloat(), profile)
      reloadLayout()
    }
  }

  internal fun setRacingSteering(mode: RacingSteering) {
    if (racingSteering == mode) return
    racingSteering = mode
    if (racing) {
      looks.remove(ControlId.LEFT_STICK)
      resetAllInputs()
    }
  }

  internal fun setRacingBindings(bindings: RacingBindings, burnoutLabels: Boolean) {
    if (racingBindings == bindings && burnoutRacingLabels == burnoutLabels) return
    if (racing) resetAllInputs()
    racingBindings = bindings
    burnoutRacingLabels = burnoutLabels
    looks.clear()
    invalidate()
  }

  override fun onDetachedFromWindow() {
    editing = false
    menuTouches.cancel()
    removeCallbacks(retryRedraw)
    wantedSince = 0L
    resetAllInputs()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      nodes.values.forEach { it.discardDisplayList() }
    }
    nodes.clear()
    looks.clear()
    super.onDetachedFromWindow()
  }

  override fun onVisibilityChanged(changedView: View, visibility: Int) {
    super.onVisibilityChanged(changedView, visibility)
    if (changedView === this && visibility != VISIBLE) {
      resetAllInputs()
    }
  }

  private fun press(id: ControlId, pointer: Int, latchNew: Boolean = true) {
    held[id] = pointer
    if (id.kind == ControlKind.CUSTOM) {
      startSource(sourceOf(id))
      return
    }
    val pressed = if (id.kind == ControlKind.MACRO) layout?.get(id)?.macroButtons.orEmpty()
      else buttonOf(id)?.let { setOf(mapped(it)) }.orEmpty()
    touchButtons.replace(id, pressed, toggleButtons(), latchNew)
  }

  private fun release(id: ControlId) {
    if (held.remove(id) == null) return
    if (id.kind == ControlKind.CUSTOM) stopSource(sourceOf(id))
    else touchButtons.replace(id, emptySet(), toggleButtons())
  }

  private fun mapped(button: Button) = if (racing) racingBindings[button] else button

  private fun moveStick(i: Int, x: Float, y: Float) {
    val s = layout?.get(if (i == 0) ControlId.LEFT_STICK else ControlId.RIGHT_STICK) ?: return
    val radius = if (i == 0 && racing && racingSteering == RacingSteering.WHEEL)
      s.radius * RacingControlPainter.WHEEL_RADIUS else s.radius
    var dx = (x - if (i == 0 && dynActive) dynCx else s.cx) / radius
    var dy = (y - if (i == 0 && dynActive) dynCy else s.cy) / radius
    if (i == 0 && racing && racingSteering == RacingSteering.ARROWS) {
      dx = when {
        dx < -STICK_DEAD_ZONE -> -1f
        dx > STICK_DEAD_ZONE -> 1f
        else -> 0f
      }
      dy = 0f
    } else {
      val m = hypot(dx, dy)
      if (m > 1f) {
        dx /= m
        dy /= m
      }
      if (m < STICK_DEAD_ZONE) {
        dx = 0f
        dy = 0f
      }
    }
    stickPos[i].set(dx, dy) // the knob follows the finger; only what the game gets is inverted
    val ox = if (i == 1 && touchLook.invertX) -dx else dx
    val oy = if (i == 1 && touchLook.invertY) -dy else dy
    listener?.onStickMoved(if (i == 0) Stick.LEFT else Stick.RIGHT, ox, oy)
  }

  private fun releaseStick(i: Int) {
    if (i == 0) dynActive = false
    stickPointer[i] = -1
    stickPos[i].set(0f, 0f)
    listener?.onStickMoved(if (i == 0) Stick.LEFT else Stick.RIGHT, 0f, 0f)
  }

  // ------------------------------------------------------- swipe to look

  /*
   * The look finger's moves go to the engine as they arrive (each with its own
   * time); a tick every few ms, while there is motion to play out, reads the
   * stick from it and sends it. All on this (the UI) thread, which every other
   * input reaches the listener on. Nothing is drawn: the finger leaves no mark,
   * so a swipe costs the overlay no redraws.
   *
   * The output runs down by time, not by an event: a finger lifted, held still
   * or cancelled lets it fall to zero within a few frames, so it cannot stay
   * on.
   */
  private val lookEngine = TouchLookEngine().also { it.playDp = (LOOK_PLAY_PX / density).toDouble() }
  private var enhancedLookPointer = -1
  private var lookX = 0f
  private var lookY = 0f
  private var lookSentX = 0f
  private var lookSentY = 0f
  private var lookRunning = false
  private val lookHandler = Handler(Looper.getMainLooper())
  private val lookTick = Runnable { lookStep() }

  private fun startLook(event: MotionEvent, index: Int, pointer: Int) {
    enhancedLookPointer = pointer
    lookX = event.getX(index)
    lookY = event.getY(index)
    lookEngine.beginStroke(event.eventTime.toDouble())
  }

  /** The look finger's moves in this event: the batched ones first, each at its own time, then the latest. */
  private fun lookMove(event: MotionEvent, index: Int) {
    val arrival = SystemClock.uptimeMillis().toDouble()
    var x = lookX
    var y = lookY
    for (h in 0 until event.historySize) {
      val hx = event.getHistoricalX(index, h)
      val hy = event.getHistoricalY(index, h)
      lookEngine.addMove(
        event.getHistoricalEventTime(h).toDouble(), arrival,
        ((hx - x) / density).toDouble(), ((hy - y) / density).toDouble(),
      )
      x = hx
      y = hy
    }
    val nx = event.getX(index)
    val ny = event.getY(index)
    lookEngine.addMove(
      event.eventTime.toDouble(), arrival,
      ((nx - x) / density).toDouble(), ((ny - y) / density).toDouble(),
    )
    lookX = nx
    lookY = ny
    if (!lookRunning) {
      lookRunning = true
      lookHandler.post(lookTick)
    }
  }

  private fun lookStep() {
    if (!lookOn) {
      stopLook()
      return
    }
    val c = touchLook
    val more = lookEngine.sample(
      SystemClock.uptimeMillis().toDouble(),
      c.smoothing.toDouble(),
      c.sensitivity / 100.0,
      c.verticalSensitivity / 100.0,
      c.deadZone / 100.0,
      c.accel,
    )
    sendLook(lookEngine.outX, lookEngine.outY)
    if (more) {
      lookHandler.postDelayed(lookTick, LOOK_TICK_MS)
    } else {
      lookRunning = false
    }
  }

  /** The look's stick to the listener when it changed (a swipe up is the stick up, as the on-screen stick's drag is). */
  private fun sendLook(x: Float, y: Float) {
    if (x == lookSentX && y == lookSentY) return
    lookSentX = x
    lookSentY = y
    listener?.onStickMoved(Stick.RIGHT, if (touchLook.invertX) -x else x, if (touchLook.invertY) -y else y)
  }

  /** Ends the look at once: the finger forgotten, the stick centred. */
  private fun stopLook() {
    enhancedLookPointer = -1
    lookEngine.clear()
    lookHandler.removeCallbacks(lookTick)
    lookRunning = false
    sendLook(0f, 0f)
  }

  /* Eight ways: 45-degree sectors around the axes; the middle is neutral. */
  private fun moveDpad(x: Float, y: Float) {
    val s = layout?.get(ControlId.DPAD) ?: return
    val dx = x - s.cx
    val dy = y - s.cy
    var bits = 0
    if (hypot(dx, dy) > s.radius * 0.22f) {
      val deg = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() // 0 right, 90 down
      val sector = (((deg + 360f + 22.5f) % 360f) / 45f).toInt()
      bits = when (sector) {
        0 -> ControlPainter.DPAD_RIGHT
        1 -> ControlPainter.DPAD_RIGHT or ControlPainter.DPAD_DOWN
        2 -> ControlPainter.DPAD_DOWN
        3 -> ControlPainter.DPAD_DOWN or ControlPainter.DPAD_LEFT
        4 -> ControlPainter.DPAD_LEFT
        5 -> ControlPainter.DPAD_LEFT or ControlPainter.DPAD_UP
        6 -> ControlPainter.DPAD_UP
        else -> ControlPainter.DPAD_UP or ControlPainter.DPAD_RIGHT
      }
    }
    setDpad(bits)
  }

  private fun setDpad(bits: Int) {
    if (bits == dpadBits) return
    val directions = DPAD_BUTTONS.mapNotNullTo(mutableSetOf()) { (bit, button) ->
      if (bits and bit != 0) mapped(button) else null
    }
    touchButtons.replace(ControlId.DPAD, directions, toggleButtons())
    dpadBits = bits
  }

  // ------------------------------- custom buttons, double taps, turbo, the dynamic stick

  /*
   * What the custom buttons 0, 1, 2 and the double taps (left, right) press: a "source" holds the pad buttons
   * it is mapped to for as long as its finger is down. With turbo the hold pulses instead (down for the first
   * half of a period, up for the second) while the finger stays. A finger on custom 0 or 1, and the second tap
   * of a double tap, is also the look finger if the look has none: it holds the button and turns the camera,
   * like a fire button in a shooter.
   */
  private val sourceButtons = Array(TouchLookConfig.SOURCES) { emptySet<Button>() }
  private val sourceHeld = BooleanArray(TouchLookConfig.SOURCES)
  private val sourceAsserted = BooleanArray(TouchLookConfig.SOURCES)
  private val sourceSince = LongArray(TouchLookConfig.SOURCES)
  private val tapPointer = intArrayOf(-1, -1)
  private val tapDetector = DoubleTapDetector(TAP_MAX_MS, TAP_SLOP_DP * density, TAP_NEAR_DP * density)
  private var turboRunning = false
  private val turboTick = Runnable { turboStep() }

  private fun sourceOf(id: ControlId) = when (id) {
    ControlId.CUSTOM_0 -> TouchLookConfig.BUTTON_0
    ControlId.CUSTOM_1 -> TouchLookConfig.BUTTON_1
    else -> TouchLookConfig.BUTTON_2
  }

  private fun rebuildSources() {
    for (i in 0 until TouchLookConfig.SOURCES) {
      sourceButtons[i] = touchLook.targets(i)
        .mapNotNull { name -> Button.entries.firstOrNull { it.name == name } }
        .toSet()
    }
  }

  private fun startSource(i: Int) {
    if (sourceHeld[i]) return
    sourceHeld[i] = true
    sourceSince[i] = SystemClock.uptimeMillis()
    applySource(i, sourceSince[i])
    if (touchLook.hasTurbo(i) && !turboRunning) {
      turboRunning = true
      lookHandler.postDelayed(turboTick, TURBO_TICK_MS)
    }
  }

  private fun stopSource(i: Int) {
    if (!sourceHeld[i]) return
    sourceHeld[i] = false
    applySource(i, SystemClock.uptimeMillis())
  }

  /** Brings the source's buttons to what they should be now: held, and, with turbo, in the down half of a period. */
  private fun applySource(i: Int, now: Long) {
    val want = sourceHeld[i] && (!touchLook.hasTurbo(i) || Turbo.pressed(now - sourceSince[i], touchLook.turboMs))
    if (want == sourceAsserted[i]) return
    sourceAsserted[i] = want
    touchButtons.replaceMomentary(i, if (want) sourceButtons[i] else emptySet())
  }

  private fun turboStep() {
    val now = SystemClock.uptimeMillis()
    var any = false
    for (i in 0 until TouchLookConfig.SOURCES) {
      if (sourceHeld[i] && touchLook.hasTurbo(i)) {
        applySource(i, now)
        any = true
      }
    }
    if (any) {
      lookHandler.postDelayed(turboTick, TURBO_TICK_MS)
    } else {
      turboRunning = false
    }
  }

  /** The T button: swipe to look on or off, while playing. The game's setting follows, as the menu's does. */
  private fun toggleLook() {
    val next = touchLook.copy(enabled = !touchLook.enabled)
    touchLook = next // only the switch changed: nothing held is let go
    onLookSwitched?.invoke(next.enabled)
  }

  /**
   * A touch came down. On a control, that control takes it (a held custom button 0 or 1 also takes the look).
   * On empty space it is the second tap of a double tap (held: on the right half it also turns the camera,
   * on the left half it is also the dynamic left stick), or turns the camera, or is the dynamic left stick's.
   */
  private fun touchDown(event: MotionEvent, index: Int, pointer: Int, x: Float, y: Float) {
    val id = hit(x, y)
    if (id != null) {
      down(x, y, pointer, event.eventTime)
      if ((id == ControlId.CUSTOM_0 || id == ControlId.CUSTOM_1) && held[id] == pointer && lookOn && enhancedLookPointer == -1) {
        startLook(event, index, pointer)
      }
      return
    }
    val side = if (x < width / 2f) 0 else 1
    val source = TouchLookConfig.TAP_LEFT + side
    val second = tapDetector.down(pointer, event.eventTime, x, y, side, sourceButtons[source].isNotEmpty())
    if (second) {
      tapPointer[side] = pointer
      startSource(source)
      if (side == 1) {
        if (lookOn && enhancedLookPointer == -1) startLook(event, index, pointer)
      } else if (dynStickOn && stickPointer[0] == -1) {
        startDynamicStick(x, y, pointer)
      }
    } else if (lookOn && enhancedLookPointer == -1 && inLookArea(x)) {
      startLook(event, index, pointer)
    } else if (dynStickOn && side == 0 && stickPointer[0] == -1) {
      startDynamicStick(x, y, pointer)
    } else {
      down(x, y, pointer, event.eventTime)
    }
  }

  // the dynamic left stick: centred where the finger came down, drawn there while it is down
  private var dynActive = false
  private var dynCx = 0f
  private var dynCy = 0f
  private val dynSpec = ControlSpec(ControlId.LEFT_STICK, 0f, 0f, 1f)

  private fun startDynamicStick(x: Float, y: Float, pointer: Int) {
    dynActive = true
    dynCx = x
    dynCy = y
    stickPointer[0] = pointer
    moveStick(0, x, y)
  }

  /** The left stick's size and opacity, at the dynamic stick's place. */
  private fun dynamicSpec(s: ControlSpec): ControlSpec {
    dynSpec.cx = dynCx
    dynSpec.cy = dynCy
    dynSpec.radius = s.radius
    dynSpec.visible = s.visible
    dynSpec.opacity = s.opacity
    return dynSpec
  }

  private fun stickIndex(id: ControlId) = if (id == ControlId.LEFT_STICK) 0 else 1

  private fun buttonOf(id: ControlId): Button? = when (id) {
    ControlId.A -> Button.A
    ControlId.B -> Button.B
    ControlId.X -> Button.X
    ControlId.Y -> Button.Y
    ControlId.WHITE -> Button.WHITE
    ControlId.BLACK -> Button.BLACK
    ControlId.BACK -> Button.BACK
    ControlId.START -> Button.START
    ControlId.LEFT_TRIGGER -> Button.LEFT_TRIGGER
    ControlId.RIGHT_TRIGGER -> Button.RIGHT_TRIGGER
    ControlId.LEFT_STICK_CLICK -> Button.LEFT_STICK_BUTTON
    ControlId.RIGHT_STICK_CLICK -> Button.RIGHT_STICK_BUTTON
    else -> null
  }

  // ---------------------------------------------------------------- editing

  private fun editTouch(event: MotionEvent) {
    val l = layout ?: return
    val index = event.actionIndex
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        val x = event.getX(index)
        val y = event.getY(index)
        dragPointer = event.getPointerId(index)
        val sel = selected
        if (sel != null && onHandle(l[sel], x, y)) {
          dragMode = Drag.RESIZE
          return
        }
        val id = editHit(x, y)
        select(id)
        if (id != null) {
          dragMode = Drag.MOVE
          dragOffset.set(l[id].cx - x, l[id].cy - y)
        } else {
          dragMode = Drag.NONE
        }
      }
      MotionEvent.ACTION_POINTER_DOWN -> {
        val sel = selected ?: return
        if (event.pointerCount == 2) {
          pinchStart = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
          pinchStartRadius = l[sel].radius
          dragMode = Drag.PINCH
        }
      }
      MotionEvent.ACTION_MOVE -> {
        val sel = selected ?: return
        val s = l[sel]
        when (dragMode) {
          Drag.MOVE -> {
            val i = event.findPointerIndex(dragPointer)
            if (i < 0) return
            s.cx = (event.getX(i) + dragOffset.x).coerceIn(0f, width.toFloat())
            s.cy = (event.getY(i) + dragOffset.y).coerceIn(0f, height.toFloat())
            onLayoutChanged?.invoke()
          }
          Drag.RESIZE -> {
            val i = event.findPointerIndex(dragPointer)
            if (i < 0) return
            val b = max(abs(event.getX(i) - s.cx), abs(event.getY(i) - s.cy))
            setRadius(s, b / ControlPainter.reach(s.id.kind))
          }
          Drag.PINCH -> if (event.pointerCount >= 2 && pinchStart > 0f) {
            val d = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            setRadius(s, pinchStartRadius * d / pinchStart)
          }
          Drag.NONE -> {}
        }
      }
      MotionEvent.ACTION_POINTER_UP -> if (dragMode == Drag.PINCH) {
        dragMode = Drag.NONE
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
        dragMode = Drag.NONE
        dragPointer = -1
      }
    }
  }

  /* Editing reaches hidden controls too, so they can be shown again. */
  private fun editHit(x: Float, y: Float): ControlId? {
    val l = layout ?: return null
    var best: ControlId? = null
    var bestScore = Float.MAX_VALUE
    for (s in l.controls.values) {
      val reach = s.radius * ControlPainter.reach(s.id.kind)
      val score = max(abs(x - s.cx), abs(y - s.cy)) / reach
      if (score <= 1f && score < bestScore) {
        best = s.id
        bestScore = score
      }
    }
    return best
  }

  private fun onHandle(s: ControlSpec, x: Float, y: Float): Boolean {
    val b = s.radius * ControlPainter.reach(s.id.kind)
    return hypot(x - (s.cx + b), y - (s.cy + b)) <= handleRadius() * 1.6f
  }

  private fun setRadius(s: ControlSpec, r: Float) {
    s.radius = r.coerceIn(OverlayStore.minRadius(height.toFloat()), OverlayStore.maxRadius(height.toFloat()))
    onLayoutChanged?.invoke()
  }

  private fun select(id: ControlId?) {
    if (selected != id) {
      selected = id
      onSelectionChanged?.invoke(id)
    }
  }

  /** The control being edited, or null. */
  fun selectedControl(): ControlId? = selected

  internal fun macroButtons(id: ControlId): Set<Button> = layout?.controls?.get(id)?.macroButtons.orEmpty()

  internal fun toggleButtons(): Set<Button> = layout?.toggleButtons.orEmpty()

  internal fun setToggleButtons(buttons: Set<Button>) {
    if (editing) layout?.toggleButtons = buttons.intersect(TouchMacros.buttons.toSet())
  }

  internal fun canAddMacro(): Boolean {
    val controls = layout?.controls ?: return false
    return TouchMacros.slots.any { it !in controls }
  }

  internal fun editMacro(slot: ControlId?, buttons: Set<Button>): Boolean {
    val controls = layout?.controls ?: return false
    if (!editing || !TouchMacros.valid(buttons)) return false
    val id = slot ?: TouchMacros.slots.firstOrNull { it !in controls } ?: return false
    if (id.kind != ControlKind.MACRO || (slot != null && id !in controls)) return false
    controls.getOrPut(id) { defaultSpec(id) }.macroButtons = buttons.toSet()
    select(id)
    onLayoutChanged?.invoke()
    invalidate()
    return true
  }

  internal fun deleteSelectedMacro() {
    val id = selected?.takeIf { it.kind == ControlKind.MACRO } ?: return
    if (!editing) return
    layout?.controls?.remove(id)
    looks.remove(id)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) nodes.remove(id)?.discardDisplayList()
    select(null)
    onLayoutChanged?.invoke()
    invalidate()
  }

  /** Also reaches a hidden control or one covered by the editor panel. Null is the legacy all-controls scope. */
  fun selectNextControl() {
    val at = selected?.ordinal ?: -1
    val controls = layout?.controls ?: return
    select(ControlId.entries.firstOrNull { it.ordinal > at && it in controls })
    invalidate()
  }

  fun selectAllControls() { select(null); invalidate() }

  fun setScalePercent(percent: Int) {
    val l = layout ?: return
    val targets = selected?.let { listOf(l[it]) } ?: l.controls.values
    for (s in targets) setRadius(s, defaultSpec(s.id).radius * percent / 100f)
    invalidate()
  }

  /** Retain legal legacy sizes outside the usual 40..160% slider span. */
  fun scaleBounds(): IntRange {
    val l = layout ?: return 40..160
    val radii = (selected?.let { setOf(it) } ?: l.controls.keys).map { defaultSpec(it).radius }
    val low = radii.maxOf { ceil(OverlayStore.minRadius(height.toFloat()) / it * 100).toInt() }
    val high = radii.minOf { floor(OverlayStore.maxRadius(height.toFloat()) / it * 100).toInt() }
    val current = scalePercent() ?: 100
    return minOf(maxOf(40, low), current)..maxOf(minOf(160, high), current)
  }

  fun setOpacityPercent(percent: Int) {
    val l = layout ?: return
    val targets = selected?.let { listOf(l[it]) } ?: l.controls.values
    for (s in targets) s.opacity = (percent / 100f).coerceIn(OverlayStore.MIN_OPACITY, 1f)
    onLayoutChanged?.invoke()
    invalidate()
  }

  /** Reset this control's appearance; its position and visibility are deliberately retained. */
  fun resetSelectedAppearance() {
    val id = selected ?: return
    val s = layout?.get(id) ?: return
    val d = defaultSpec(id)
    s.radius = d.radius
    s.opacity = d.opacity
    onLayoutChanged?.invoke()
    invalidate()
  }

  /**
   * The selected control's size against its default, in percent; none
   * selected, every control's if they share one, else null (they differ).
   */
  fun scalePercent(): Int? {
    val l = layout ?: return null
    fun percent(id: ControlId) = (l[id].radius / defaultSpec(id).radius * 100f).roundToInt()
    val id = selected
    if (id != null) {
      return percent(id)
    }
    return l.controls.keys.map(::percent).distinct().singleOrNull()
  }

  private fun defaultSpec(id: ControlId): ControlSpec = if (id.kind == ControlKind.MACRO)
    OverlayStore.macroDefault(id, width.toFloat(), height.toFloat(), profile) else checkNotNull(defaults)[id]

  fun isSelectedVisible(): Boolean = selected?.let { layout?.get(it)?.visible } ?: true

  /** Grows or shrinks the selected control (none selected: every control, each in place). */
  fun resize(factor: Float) {
    val l = layout ?: return
    val targets = selected?.let { listOf(l[it]) } ?: l.controls.values
    for (s in targets) {
      setRadius(s, s.radius * factor)
    }
    invalidate()
  }

  /** Hides the selected control, or shows it again (menu visibility is managed by the access policy). */
  fun toggleSelectedVisible() {
    val l = layout ?: return
    val id = selected ?: return
    if (id == ControlId.MENU) return
    l[id].visible = !l[id].visible
    onLayoutChanged?.invoke()
    invalidate()
  }

  /**
   * The selected control's opacity in percent; none selected, every
   * control's if they share one, else null (they differ).
   */
  fun opacityPercent(): Int? {
    val l = layout ?: return null
    val id = selected
    if (id != null) {
      return (l[id].opacity * 100f).roundToInt()
    }
    val all = l.controls.values.map { (it.opacity * 100f).roundToInt() }.distinct()
    return all.singleOrNull()
  }

  /** Makes the selected control (none selected: every control) more or less see-through. */
  fun changeOpacity(delta: Float) {
    val l = layout ?: return
    val targets = selected?.let { listOf(l[it]) } ?: l.controls.values
    for (s in targets) {
      // In whole steps, so the controls changed together stay equal.
      val v = ((s.opacity + delta) * 10f).roundToInt() / 10f
      s.opacity = v.coerceIn(OverlayStore.MIN_OPACITY, 1f)
    }
    onLayoutChanged?.invoke()
    invalidate()
  }

  /** Keeps the layout for the next game and the next edit. */
  fun saveLayout(): Boolean {
    val l = layout ?: return false
    if (!editing) return OverlayStore.save(context, l, width.toFloat(), height.toFloat(), profile, layoutKey)
    editSession.begin(l)
    return editSession.save { OverlayStore.save(context, l, width.toFloat(), height.toFloat(), profile, layoutKey) }
  }

  /** The default layout (kept once saved). */
  fun resetLayout() {
    if (width == 0 || height == 0) return
    layout = OverlayStore.defaults(width.toFloat(), height.toFloat(), profile)
    select(null)
    onLayoutChanged?.invoke()
    invalidate()
  }

  fun hasGameLayout(): Boolean = layoutKey?.let { OverlayStore.hasOwn(context, profile, it) } ?: false

  fun resetGameLayout(): Boolean {
    val key = layoutKey ?: return false
    OverlayStore.reset(context, profile, key)
    reloadLayout()
    return !hasGameLayout()
  }

  /** Drops unsaved edits. */
  fun reloadLayout() {
    if (width == 0 || height == 0) return
    layout = editSession.cancel() ?: OverlayStore.load(context, width.toFloat(), height.toFloat(), profile, layoutKey)
    select(null)
    onLayoutChanged?.invoke()
    invalidate()
  }

  private companion object {
    const val STICK_DEAD_ZONE = 0.15f

    /** How often the look's stick is read and sent while there is motion (ms): well over a game's frame rate. */
    const val LOOK_TICK_MS = 4L

    /** How far a resting finger's reading may wander before it counts as a move (pixels): the flicker of a touch panel. */
    const val LOOK_PLAY_PX = 2.5f

    /** How often a turbo's buttons are brought to where the period puts them (ms). */
    const val TURBO_TICK_MS = 5L

    /** A tap: a touch that lifts within this (ms) and has moved less than this (dp)... */
    const val TAP_MAX_MS = 220L
    const val TAP_SLOP_DP = 14f

    /** ...and a double tap's second touch lands within this (dp) of the first. */
    const val TAP_NEAR_DP = 140f
    val ACCENT = 0xFF8BC34A.toInt()
    val DPAD_BUTTONS = listOf(
      ControlPainter.DPAD_UP to Button.DPAD_UP,
      ControlPainter.DPAD_DOWN to Button.DPAD_DOWN,
      ControlPainter.DPAD_LEFT to Button.DPAD_LEFT,
      ControlPainter.DPAD_RIGHT to Button.DPAD_RIGHT,
    )
  }
}
