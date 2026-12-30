package com.rfandango.haku_x.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnNextLayout
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ui.theme.gamePalette
import androidx.compose.ui.graphics.toArgb

/** The action grid shares its buttons with the single-column reorder editor. */
internal class PauseMenu(private val context: Context, gameTitle: String?, actions: List<Action>) {
  data class Action(val id: PauseActionId, val label: String, val run: () -> Unit, val showByDefault: Boolean = true)

  private val density = context.resources.displayMetrics.density
  private fun dp(value: Int) = (value * density).toInt()
  private val compact = context.resources.configuration.screenHeightDp < 420
  private val panelWidth = minOf(dp(680), (context.resources.configuration.screenWidthDp * density * .92f).toInt())
  private val twoColumns = panelWidth >= dp(448) * context.resources.configuration.fontScale.coerceAtLeast(1f)
  private val gap = dp(if (compact) 6 else 10)
  private val colors = gamePalette(context)
  private val menuTextColor = colors.onSurface.toArgb()
  private val accent = colors.primary.toArgb()
  private fun background(fill: Int, outline: Int) = GradientDrawable().apply {
    setColor(fill); cornerRadius = dp(18).toFloat(); setStroke(dp(1), outline)
  }
  val view: FrameLayout = object : FrameLayout(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
      val consumed = trackTouch(event)
      if (cancelRowTouch) {
        cancelRowTouch = false
        val cancel = MotionEvent.obtain(event)
        try {
          cancel.action = MotionEvent.ACTION_CANCEL
          super.dispatchTouchEvent(cancel)
        } finally { cancel.recycle() }
      }
      return if (consumed) true else super.dispatchTouchEvent(event)
    }
  }.apply {
    val inset = dp(if (compact) 4 else 10)
    setPadding(inset, inset, inset, inset)
  }
  private val prefs = context.getSharedPreferences("pause_menu", Context.MODE_PRIVATE)
  private var savedOrder = PauseOrder.read(prefs.getString("order", "").orEmpty())
  private var savedVisibility = PauseOrder.readVisibility(prefs.getString("visibility", "").orEmpty())
  private val visibilityOverrides = savedVisibility.toMutableMap()
  private val defaults = actions.associate { it.id to it.showByDefault }
  private val required = setOf(PauseActionId.EXIT, PauseActionId.RESUME, PauseActionId.QUICK_SETTINGS)
  private val primary = listOf(
    PauseActionId.RESUME, PauseActionId.QUICK_SETTINGS,
    PauseActionId.QUICK_SAVE, PauseActionId.QUICK_LOAD,
    PauseActionId.GAME_CONTROLS, PauseActionId.GRAPHICS,
    PauseActionId.FAST_FORWARD, PauseActionId.SCREENSHOT,
    PauseActionId.RESTART, PauseActionId.EXIT,
  )
  private val defaultOrder = actions.map { it.id }.sortedBy { id ->
    primary.indexOf(id).takeIf { it >= 0 } ?: primary.size
  }
  private val order = PauseOrder.arrange(defaultOrder, savedOrder).toMutableList()
  private val buttons: Map<PauseActionId, Button>
  private val checks: Map<PauseActionId, CheckBox>
  private val rows: Map<PauseActionId, View>
  private val scroll: ScrollView
  private val column: LinearLayout
  private val editor: LinearLayout
  private val header: LinearLayout
  private var editing = false
  private var useDefault = savedOrder.isEmpty()
  private var held: PauseActionId? = null
  private var drag: PauseActionId? = null
  private var pointer = MotionEvent.INVALID_POINTER_ID
  private var fingerY = 0f
  private var dragOffset = 0f
  private var cancelRowTouch = false
  private val screenLocation = IntArray(2)
  var onAction: ((Action) -> Unit)? = null

  init {
    val panel = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      val inset = dp(if (compact) 10 else 18)
      setPadding(inset, inset, inset, inset)
      background = background(colors.surface.toArgb(), accent)
      clipToOutline = true
    }
    view.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    val iconSize = dp(if (compact) 36 else 48)
    header.addView(ImageView(context).apply { setImageResource(R.mipmap.ic_launcher); importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(iconSize, iconSize))
    val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
    titles.addView(TextView(context).apply { text = context.getString(R.string.ui_pause_title); textSize = 20f; setTextColor(menuTextColor); setTypeface(typeface, Typeface.BOLD) })
    if (!gameTitle.isNullOrBlank()) titles.addView(TextView(context).apply {
      text = gameTitle; textSize = 14f; setTextColor(accent)
      maxLines = if (compact) 1 else 2
      ellipsize = android.text.TextUtils.TruncateAt.END
    })
    header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    panel.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })

    scroll = ScrollView(context).apply {
      isFillViewport = true
      isScrollbarFadingEnabled = false
      scrollBarStyle = android.view.View.SCROLLBARS_INSIDE_INSET
    }
    panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    column = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      clipChildren = false
    }
    scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    buttons = actions.associate { action ->
      action.id to MenuButton(context).apply {
        text = action.label; isAllCaps = false; textSize = if (compact) 14f else 16f
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        if (action.id == PauseActionId.RESUME) setTypeface(typeface, Typeface.BOLD)
        minHeight = dp(if (compact) 48 else 54)
        setPadding(dp(12), dp(6), dp(12), dp(6)); setTextColor(menuTextColor)
        isFocusableInTouchMode = true
        setOnFocusChangeListener { _, _ -> style(action.id) }
        setOnClickListener {
          if (editing) pick(action.id) else onAction?.invoke(action)
        }
        setOnLongClickListener {
          if (!editing) return@setOnLongClickListener true
          if (pointer == MotionEvent.INVALID_POINTER_ID) {
            pick(action.id)
          } else {
            startDrag(action.id)
          }
          true
        }
      }
    }
    checks = actions.filterNot { it.id in required }.associate { action ->
      action.id to CheckBox(context).apply {
        contentDescription = context.getString(R.string.pause_reorder_show, action.label)
        setOnClickListener {
          if (isChecked == defaults.getValue(action.id)) visibilityOverrides.remove(action.id)
          else visibilityOverrides[action.id] = isChecked
        }
      }
    }
    rows = actions.associate { action ->
      action.id to LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(buttons.getValue(action.id), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        checks[action.id]?.let { addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
      }
    }
    showOrder(order)
    editor = LinearLayout(context).apply {
      visibility = View.GONE
      orientation = LinearLayout.VERTICAL
      addView(TextView(context).apply {
        setText(R.string.pause_reorder_help)
        setTextColor(menuTextColor)
        textSize = 12f
        setPadding(dp(4), dp(4), dp(4), 0)
      })
      addView(footerButton(R.string.pause_reorder_reset) {
        setHeld(null)
        useDefault = true
        visibilityOverrides.clear()
        showOrder(defaultOrder)
        focus(PauseActionId.RESUME)
      })
      addView(LinearLayout(context).apply {
        addView(footerButton(android.R.string.cancel) { finishEdit(false) },
          LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(footerButton(R.string.pause_reorder_done) { finishEdit(true) },
          LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
      })
    }
    panel.addView(editor)
    view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
      override fun onViewAttachedToWindow(view: View) = Unit
      override fun onViewDetachedFromWindow(view: View) = stopDrag()
    })
  }

  private fun footerButton(label: Int, action: () -> Unit) = Button(context).apply {
    setText(label)
    isAllCaps = false
    setOnClickListener { action() }
  }

  private fun style(id: PauseActionId) {
    val button = buttons.getValue(id)
    val selected = button.hasFocus() || id == held
    val fill = when {
      selected -> accent
      id == PauseActionId.EXIT -> colors.errorContainer.toArgb()
      id == PauseActionId.RESUME -> colors.primaryContainer.toArgb()
      else -> colors.surfaceContainerHigh.toArgb()
    }
    button.setTextColor(when {
      selected -> colors.onPrimary.toArgb()
      id == PauseActionId.EXIT -> colors.onErrorContainer.toArgb()
      else -> menuTextColor
    })
    button.background = background(fill, if (selected) accent else Color.TRANSPARENT)
    button.contentDescription = if (id == held)
      context.getString(R.string.pause_reorder_picked, button.text) else null
  }

  private fun showOrder(ids: List<PauseActionId>) {
    val next = ids.toList()
    order.clear()
    order.addAll(next)
    column.removeAllViews()
    // Cells in the grid belong to horizontal bands. In edit mode each row must
    // be a direct child of column so its position matches the drag index.
    val grid = twoColumns && !editing
    var band: LinearLayout? = null
    for (id in order) {
      val row = rows.getValue(id)
      (row.parent as? ViewGroup)?.removeView(row)
      row.animate().cancel()
      row.translationY = 0f
      val shown = id in required || (visibilityOverrides[id] ?: defaults.getValue(id))
      if (!editing && !shown) continue
      checks[id]?.apply {
        isChecked = shown
        visibility = if (editing) View.VISIBLE else View.GONE
      }
      if (grid) {
        val line = band ?: LinearLayout(context).also {
          column.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
        }
        line.addView(row, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
          if (line.childCount != 0) marginStart = gap
        })
        band = line.takeIf { it.childCount == 1 }
      } else {
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
      }
      style(id)
    }
  }

  private fun focus(id: PauseActionId) {
    buttons[id]?.let { button ->
      button.requestFocus()
      button.post {
        if (button.hasFocus()) {
          val bounds = Rect(0, 0, button.width, button.height)
          button.requestRectangleOnScreen(bounds, true)
        }
      }
    }
  }

  fun startEdit() {
    editing = true
    if (compact) header.visibility = View.GONE
    editor.visibility = View.VISIBLE
    showOrder(order)
    focus(PauseActionId.RESUME)
  }

  private fun finishEdit(save: Boolean) {
    stopDrag()
    setHeld(null)
    if (save) {
      val next = if (useDefault) emptyList() else PauseOrder.remember(order, savedOrder)
      if (!prefs.edit().putString("order", PauseOrder.write(next))
          .putString("visibility", PauseOrder.writeVisibility(visibilityOverrides)).commit()) {
        Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
        return
      }
      savedOrder = next
      savedVisibility = visibilityOverrides.toMap()
    }
    visibilityOverrides.clear()
    visibilityOverrides.putAll(savedVisibility)
    useDefault = savedOrder.isEmpty()
    editing = false
    header.visibility = View.VISIBLE
    editor.visibility = View.GONE
    showOrder(PauseOrder.arrange(defaultOrder, savedOrder))
    focus(PauseActionId.RESUME)
  }

  private fun setHeld(id: PauseActionId?) {
    val old = held
    held = id
    old?.let(::style)
    id?.let(::style)
  }

  private fun pick(id: PauseActionId) {
    setHeld(id.takeUnless { held == it })
    focus(id)
  }

  private fun startDrag(id: PauseActionId) {
    val row = rows.getValue(id)
    row.getLocationOnScreen(screenLocation)
    dragOffset = screenLocation[1] + row.height / 2f - fingerY
    setHeld(id)
    drag = id
    cancelRowTouch = true
    row.translationZ = dp(8).toFloat()
    scroll.postOnAnimation(dragFrame)
  }

  private fun move(id: PauseActionId, destination: Int) {
    val current = order.indexOf(id)
    if (destination !in order.indices || current == destination) return
    val positions = rows.values.associateWith { it.top + it.translationY }
    val row = rows.getValue(id)
    useDefault = false
    order.removeAt(current)
    order.add(destination, id)
    column.removeViewAt(current)
    column.addView(row, destination)
    if (drag == null) focus(id)
    column.doOnNextLayout {
      val draggedRow = drag?.let(rows::get)
      for ((row, top) in positions) {
        row.animate().cancel()
        row.translationY = top - row.top
        if (row !== draggedRow) row.animate().translationY(0f).setDuration(150L).start()
      }
    }
  }

  private val dragFrame = object : Runnable {
    override fun run() {
      val id = drag ?: return
      val row = rows.getValue(id)
      scroll.getLocationOnScreen(screenLocation)
      val viewportY = fingerY - screenLocation[1]
      val edge = dp(48).coerceAtMost(scroll.height / 3)
      if (edge > 0) {
        val distance = when {
          viewportY < edge -> viewportY - edge
          viewportY > scroll.height - edge -> viewportY - (scroll.height - edge)
          else -> 0f
        }
        scroll.scrollBy(0, (distance / 4f).toInt().coerceIn(-dp(18), dp(18)))
      }
      column.getLocationOnScreen(screenLocation)
      val center = fingerY + dragOffset - screenLocation[1]
      row.translationY = center - row.top - row.height / 2f
      if (!column.isLayoutRequested) {
        val index = order.indexOf(id)
        val previous = column.getChildAt(index - 1)
        val next = column.getChildAt(index + 1)
        when {
          previous != null && center < previous.top + previous.height / 2f -> move(id, index - 1)
          next != null && center > next.top + next.height / 2f -> move(id, index + 1)
        }
      }
      scroll.postOnAnimation(this)
    }
  }

  private fun stopDrag() {
    val id = drag ?: return
    drag = null
    scroll.removeCallbacks(dragFrame)
    rows.getValue(id).apply {
      animate().cancel()
      translationY = 0f
      translationZ = 0f
    }
    buttons.getValue(id).isPressed = false
    setHeld(null)
  }

  private fun trackTouch(event: MotionEvent): Boolean {
    val action = event.actionMasked
    if (action == MotionEvent.ACTION_DOWN) pointer = event.getPointerId(0)
    val index = event.findPointerIndex(pointer)
    if (index >= 0) fingerY = event.rawY + event.getY(index) - event.y
    val consumed = drag != null
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
      (action == MotionEvent.ACTION_POINTER_UP && index == event.actionIndex)) {
      pointer = MotionEvent.INVALID_POINTER_ID
      stopDrag()
    }
    return consumed
  }

  fun attach(dialog: AlertDialog) {
    dialog.window?.apply {
      setBackgroundDrawableResource(android.R.color.transparent)
      setGravity(Gravity.CENTER)
      setLayout(panelWidth, minOf(dp(760), context.resources.displayMetrics.heightPixels))
      setDimAmount(.55f)
    }
    val initial = buttons[PauseActionId.RESUME]
    dialog.setOnKeyListener { _, key, event ->
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            if (editing && held != null) {
              setHeld(null)
            } else if (key != KeyEvent.KEYCODE_BUTTON_START || !editing) {
              val clicked = dialog.currentFocus?.takeIf { it is Button }?.performClick() ?: false
              if (!clicked && !editing) initial?.performClick()
            }
          }
          true
        }
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
          val picked = held?.takeIf { editing && drag == null }
          if (picked != null && event.action == KeyEvent.ACTION_DOWN) {
            move(picked, order.indexOf(picked) + if (key == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
          }
          picked != null
        }
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            if (drag != null) stopDrag()
            else if (held != null) setHeld(null)
            else if (editing) finishEdit(false)
            else dialog.dismiss()
          }
          true
        }
        else -> false
      }
    }
    initial?.let { button ->
      focus(PauseActionId.RESUME)
      button.post {
        if (dialog.isShowing && !editing && dialog.currentFocus !in buttons.values) focus(PauseActionId.RESUME)
      }
    }
  }

  private class MenuButton(context: Context) : Button(context) {
    private var handlingTouchRelease = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
      handlingTouchRelease = event.actionMasked == MotionEvent.ACTION_UP
      return try {
        super.onTouchEvent(event)
      } finally {
        handlingTouchRelease = false
      }
    }

    // View normally takes focus on a tap before dispatching a click. Keep the
    // gamepad focus in place so the same tap can activate this button directly.
    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean =
      !handlingTouchRelease && super.requestFocus(direction, previouslyFocusedRect)
  }
}
