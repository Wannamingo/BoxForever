package com.rfandango.haku_x.ui.settings

import android.app.AlertDialog
import android.content.Context
import android.view.*
import android.widget.*
import com.rfandango.haku_x.data.*
import com.rfandango.haku_x.R

internal class PadInspector(ctx: Context, private val capture: Boolean, private val game:String?=null, val accept:(Int)->Unit): AlertDialog(ctx) {
  private val reading = TextView(ctx).apply { setPadding(32,16,32,16); text=ctx.getString(R.string.pad_prompt) }
  private val hold = CheckBox(ctx).apply { text=ctx.getString(R.string.long_binding) }
  private val config = Controllers.load(ctx)
  private val local=game?.let { GameOverrides(ctx,it).padProfiles.activeMappings() }.orEmpty()
  private var state = PadState()
  private var device = -1
  private var peak = 0
  init {
    setTitle(if(capture) R.string.capture_pair else R.string.pad_test)
    setView(LinearLayout(ctx).apply {
      orientation=LinearLayout.VERTICAL
      addView(reading)
      if(capture) addView(hold)
    })
    if(capture) {
      reading.setText(R.string.pad_help327)
      setButton(BUTTON_NEUTRAL,ctx.getString(R.string.reset327)) { _,_ -> }
    }
    setButton(BUTTON_NEGATIVE,ctx.getString(android.R.string.cancel)) { _,_ -> }
    if(capture) setButton(BUTTON_POSITIVE,ctx.getString(android.R.string.ok)) { _,_ ->
      if(peak.countOneBits() in 2..3) accept(ShoulderShortcuts.encode(peak,hold.isChecked))
    }
    setOnShowListener { if(capture) {
      getButton(BUTTON_POSITIVE).isEnabled=false
      getButton(BUTTON_NEUTRAL).setOnClickListener {
        state=PadState(); peak=0; reading.setText(R.string.pad_help327)
        getButton(BUTTON_POSITIVE).isEnabled=false
      }
    } }
  }
  private fun update(d:InputDevice, action:()->Unit) {
    if(device!=d.id) { device=d.id; state=PadState(); peak=0 }
    action()
    val out=state.compute(local[Controllers.unitKey(d)] ?: config.profileFor(d))
    var mask=(out.buttons and 15) shl 8
    out.analog.forEachIndexed { index,v -> if(v>=153) mask=mask or (1 shl index) }
    if(mask.countOneBits()>peak.countOneBits() || (mask.countOneBits()==2 && peak.countOneBits()==2)) peak=mask
    val current=if(capture) peak else mask
    reading.text=Controllers.modelKey(d)+"\n"+ShoulderShortcuts.label(current)+"\n"+
      "LT ${out.analog[6]}  RT ${out.analog[7]}   ·   ${out.buttons.toString(16)}\n"+
      "L ${out.lx} / ${out.ly}   R ${out.rx} / ${out.ry}"
    if(capture) getButton(BUTTON_POSITIVE).isEnabled=peak.countOneBits() in 2..3
  }
  override fun dispatchKeyEvent(event:KeyEvent):Boolean {
    if(event.keyCode==KeyEvent.KEYCODE_BUTTON_START && event.action==KeyEvent.ACTION_UP) {
      if(capture && peak.countOneBits() in 2..3) accept(ShoulderShortcuts.encode(peak,hold.isChecked))
      dismiss()
      return true
    }
    val d=event.device
    if(d==null || !Controllers.isGameController(d) || event.keyCode==KeyEvent.KEYCODE_BACK ||
      event.keyCode==KeyEvent.KEYCODE_BUTTON_START) return super.dispatchKeyEvent(event)
    update(d) { state.onKey(event) }
    return true
  }
  override fun dispatchGenericMotionEvent(event:MotionEvent):Boolean {
    val d=event.device
    if(d==null || !event.isFromSource(InputDevice.SOURCE_JOYSTICK)) return super.dispatchGenericMotionEvent(event)
    update(d) { state.onMotion(event) }
    return true
  }
}
