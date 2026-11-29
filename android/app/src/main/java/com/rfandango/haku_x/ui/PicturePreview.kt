package com.rfandango.haku_x.ui

import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.PictureControl
import com.rfandango.haku_x.ui.settings.pictureLabel

/** Redraw the existing game frame through its usual presenter while the guest is paused. */
internal class PicturePreview(
  private val context: Context,
  private val original: IntArray,
  private val display: (IntArray) -> Unit,
  private val persist: (contrast: Int, gamma: Int) -> Boolean,
) {
  fun show(open: (AlertDialog.Builder, () -> Unit) -> AlertDialog) {
    val draft = original.copyOf()
    val contrast = PictureControl.CONTRAST
    val gamma = PictureControl.GAMMA
    var accepted = false
    var before = false
    val panel = LinearLayout(context).apply {
      orientation = LinearLayout.VERTICAL
      val inset = (16 * resources.displayMetrics.density).toInt()
      setPadding(inset, inset, inset, 0)
    }
    fun redraw() = display(if (before) original else draft)
    fun showBefore(active: Boolean) {
      before = active
      redraw()
    }
    fun control(field: PictureControl) {
      val name = pictureLabel(field)
      val label = TextView(context)
      val slider = SeekBar(context).apply {
        min = field.minimum
        max = field.maximum
        progress = draft[field.ordinal]
        contentDescription = context.getString(name)
      }
      fun update(value: Int) {
        label.text = context.getString(R.string.ux_picture_value, context.getString(name), value)
        draft[field.ordinal] = value
        redraw()
      }
      label.text = context.getString(R.string.ux_picture_value, context.getString(name), slider.progress)
      slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = update(progress)
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
      })
      panel.addView(label)
      panel.addView(slider)
    }
    control(contrast)
    control(gamma)
    val compare = Button(context).apply {
      text = context.getString(R.string.ux_picture_before)
      isAllCaps = false
      setOnClickListener { showBefore(!before) }
      setOnTouchListener { _, event ->
        when (event.actionMasked) {
          MotionEvent.ACTION_DOWN -> showBefore(true)
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> showBefore(false)
        }
        true
      }
      setOnKeyListener { _, code, event ->
        when (code) {
          KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
            showBefore(event.action == KeyEvent.ACTION_DOWN)
            true
          }
          else -> false
        }
      }
      setOnFocusChangeListener { _, focused -> if (!focused) showBefore(false) }
    }
    panel.addView(compare)
    val dialog = open(AlertDialog.Builder(context).setTitle(R.string.ux_picture_preview).setView(panel)
      .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.ux_picture_apply, null)) {
      display(if (accepted) draft else original)
    }
    dialog.window?.apply {
      clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
      setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
      val width = (320 * context.resources.displayMetrics.density).toInt()
      setLayout(minOf(width, context.resources.displayMetrics.widthPixels * 2 / 5),
        WindowManager.LayoutParams.WRAP_CONTENT)
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      accepted = persist(draft[contrast.ordinal], draft[gamma.ordinal])
      if (accepted) dialog.dismiss()
      else Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
    }
  }
}
