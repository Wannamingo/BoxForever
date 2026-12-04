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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnNextLayout
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ui.theme.AppTheme

/** View-based sidebar: fits SDL's Activity and preserves the existing menu pause lifecycle. */
internal class PauseMenu(private val context: Context, gameTitle: String?, actions: List<Action>) {
  data class Action(val id: PauseActionId, val label: String, val run: () -> Unit)

  private val density = context.resources.displayMetrics.density
  private fun dp(value: Int) = (value * density).toInt()
  private val dark = AppTheme.isDark(context)
  private val menuTextColor = if (dark) Color.rgb(235, 242, 235) else Color.rgb(18, 32, 20)
  private val accent = if (dark) Color.rgb(149, 236, 94) else Color.rgb(35, 111, 44)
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
    setPadding(dp(10), dp(10), dp(10), dp(10))
  }
  private val prefs = context.getSharedPreferences("pause_menu", Context.MODE_PRIVATE)
  private var savedOrder = PauseOrder.read(prefs.getString("order", "").orEmpty())
  private val menuActions = actions + Action(PauseActionId.REORDER, context.getString(R.string.pause_reorder)) {
    startEdit(PauseActionId.RESUME)
  }
  private val defaultOrder = menuActions.map { it.id }
  private val order = PauseOrder.arrange(defaultOrder, savedOrder).toMutableList()
  private val buttons: Map<PauseActionId, Button>
  private val scroll: ScrollView
  private val column: LinearLayout
  private val editor: LinearLayout
  private var editing = false
  private var useDefault = savedOrder.isEmpty()
  private var held: PauseActionId? = null
  private var drag: PauseActionId? = null
  private var pointer = MotionEvent.INVALID_POINTER_ID
  private var fingerY = 0f
  private var dragOffset = 0f
  private var cancelRowTouch = false
  private val screenLocation = IntArray(2)
  var onAction: ((() -> Unit) -> Unit)? = null

  init {
    val panel = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(18), dp(18), dp(18), dp(18))
      background = background(if (dark) Color.rgb(15, 23, 17) else Color.rgb(246, 250, 245), accent)
      clipToOutline = true
    }
    view.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    header.addView(ImageView(context).apply { setImageResource(R.mipmap.ic_launcher); importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(48), dp(48)))
    val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
    titles.addView(TextView(context).apply { text = context.getString(R.string.ui_pause_title); textSize = 20f; setTextColor(menuTextColor); setTypeface(typeface, Typeface.BOLD) })
    if (!gameTitle.isNullOrBlank()) titles.addView(TextView(context).apply { text = gameTitle; textSize = 14f; setTextColor(accent); maxLines = 2 })
    header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    panel.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14) })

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
    buttons = menuActions.associate { action ->
      action.id to MenuButton(context).apply {
        text = action.label; isAllCaps = false; textSize = 16f; gravity = Gravity.CENTER_VERTICAL or Gravity.START
        minHeight = dp(48); setPadding(dp(16), dp(8), dp(16), dp(8)); setTextColor(menuTextColor)
        isFocusableInTouchMode = true
        setOnFocusChangeListener { _, _ -> style(action.id) }
        setOnClickListener {
          when {
            editing -> pick(action.id)
            action.id == PauseActionId.REORDER -> action.run()
            else -> onAction?.invoke(action.run)
          }
        }
        setOnLongClickListener {
          if (pointer == MotionEvent.INVALID_POINTER_ID) {
            if (!editing) startEdit(action.id)
            pick(action.id)
          } else {
            getLocationOnScreen(screenLocation)
            dragOffset = screenLocation[1] + height / 2f - fingerY
            if (!editing) startEdit(null)
            setHeld(action.id)
            drag = action.id
            cancelRowTouch = true
            translationZ = dp(8).toFloat()
            scroll.postOnAnimation(dragFrame)
          }
          true
        }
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
      selected && dark -> Color.rgb(48, 77, 35)
      selected -> Color.rgb(201, 231, 184)
      dark -> Color.rgb(30, 43, 32)
      else -> Color.rgb(230, 240, 228)
    }
    button.background = background(fill, if (selected) accent else Color.TRANSPARENT)
    button.contentDescription = if (id == held)
      context.getString(R.string.pause_reorder_picked, button.text) else null
  }

  private fun showOrder(ids: List<PauseActionId>) {
    val next = ids.toList()
    order.clear()
    order.addAll(next)
    column.removeAllViews()
    for (id in order) {
      column.addView(buttons.getValue(id), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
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

  private fun startEdit(focused: PauseActionId?) {
    editing = true
    editor.visibility = View.VISIBLE
    focused?.let(::focus)
  }

  private fun finishEdit(save: Boolean) {
    setHeld(null)
    if (save) {
      val next = if (useDefault) emptyList() else PauseOrder.remember(order, savedOrder)
      if (!prefs.edit().putString("order", PauseOrder.write(next)).commit()) {
        Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
        return
      }
      savedOrder = next
    }
    useDefault = savedOrder.isEmpty()
    editing = false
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

  private fun move(id: PauseActionId, destination: Int) {
    val current = order.indexOf(id)
    if (destination !in order.indices || current == destination) return
    val positions = buttons.values.associateWith { it.top + it.translationY }
    val button = buttons.getValue(id)
    useDefault = false
    order.removeAt(current)
    order.add(destination, id)
    column.removeViewAt(current)
    column.addView(button, destination)
    if (drag == null) focus(id)
    column.doOnNextLayout {
      val draggedRow = drag?.let(buttons::get)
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
      val button = buttons.getValue(id)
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
      button.translationY = center - button.top - button.height / 2f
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
    buttons.getValue(id).apply {
      animate().cancel()
      translationY = 0f
      translationZ = 0f
      isPressed = false
    }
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
      setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
      setLayout(minOf((context.resources.displayMetrics.widthPixels * .7f).toInt(), dp(400)), ViewGroup.LayoutParams.MATCH_PARENT)
      setDimAmount(.55f)
    }
    val initial = buttons[PauseActionId.RESUME]
    dialog.setOnKeyListener { _, key, event ->
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_START -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            if (editing && held != null) {
              setHeld(null)
            } else if (key == KeyEvent.KEYCODE_BUTTON_A || !editing) {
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
        KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> {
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
