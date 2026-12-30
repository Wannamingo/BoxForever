package com.rfandango.haku_x.online

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.rfandango.haku_x.R

/** A non-modal native overlay. Changing voice settings does not pause the core. */
internal class GameRoomVoice(private val activity: Activity) {
  private var peer: Messenger? = null
  private var status = RoomVoiceState()
  private var held = false
  private var touchOwner: Int? = null
  private var controllerOwner: Int? = null
  private var ownerKey: Int? = null
  private val hats = mutableMapOf<Int, Int>()
  private val header = Button(activity).apply { setText(R.string.room_voice_title) }
  private val panel = LinearLayout(activity).apply {
    orientation = LinearLayout.VERTICAL
    visibility = View.GONE
    setBackgroundColor(0xE6222826.toInt())
  }
  private val label = TextView(activity).apply { setTextColor(0xFFFFFFFF.toInt()) }
  private val listen = Button(activity)
  private val mic = Button(activity)
  private val ptt = Button(activity).apply { setText(R.string.room_voice_hold) }
  private val assign = Button(activity).apply { setText(R.string.bindptt) }
  private val route = Button(activity).apply { setText(R.string.voice_route) }
  private val options = activity.getSharedPreferences("room_voice_controller",0)
  private var code = options.getInt("ptt",-1)
  private val controls = listOf(listen,mic,ptt,assign) + if(android.os.Build.VERSION.SDK_INT>=31) listOf(route) else emptyList()
  private var routed=false
  private var listening=false
  private val audioManager by lazy { activity.getSystemService(android.media.AudioManager::class.java) }
  private val devices=object:android.media.AudioDeviceCallback() {
    override fun onAudioDevicesAdded(added:Array<out android.media.AudioDeviceInfo>)=refreshRoute()
    override fun onAudioDevicesRemoved(removed:Array<out android.media.AudioDeviceInfo>)=refreshRoute()
  }
  private fun refreshRoute() {
    if(android.os.Build.VERSION.SDK_INT>=31 && listening) route.postDelayed({
      if(listening) route.text=activity.getString(R.string.voice_route)+" · "+
        (runCatching { audioManager.communicationDevice?.productName }.getOrNull()
          ?: activity.getString(R.string.default_route))
    },500)
  }
  fun dispose() {
    if(listening) audioManager.unregisterAudioDeviceCallback(devices)
    listening=false
    clearRoute()
  }
  fun clearRoute() {
    if(routed && android.os.Build.VERSION.SDK_INT>=31)
      runCatching { activity.getSystemService(android.media.AudioManager::class.java).clearCommunicationDevice() }
    routed=false
  }
  private fun audioRoute() {
    if(android.os.Build.VERSION.SDK_INT<31) return
    val audio=activity.getSystemService(android.media.AudioManager::class.java)
    val devices=runCatching { audio.availableCommunicationDevices }.getOrDefault(emptyList())
    val labels=listOf(activity.getString(R.string.default_route))+devices.map { "${it.productName} · ${it.type}" }
    android.app.AlertDialog.Builder(activity).setTitle(R.string.voice_route).setItems(labels.toTypedArray()) { _,index ->
      if(index==0) clearRoute() else {
        val selected=devices[index-1]
        if(runCatching { audio.setCommunicationDevice(selected) }.getOrDefault(false)) routed=true
        else android.widget.Toast.makeText(activity,R.string.route_failed,android.widget.Toast.LENGTH_LONG).show()
      }
      refreshRoute()
    }.show()
  }
  val view = LinearLayout(activity).apply {
    orientation = LinearLayout.VERTICAL
    visibility = View.GONE
    elevation = 8 * resources.displayMetrics.density
    addView(header)
    addView(panel)
  }
  val available get() = status.available
  private val observer = Messenger(Handler(Looper.getMainLooper()) { message ->
    if (message.what != RoomVoiceBridge.STATE) return@Handler false
    val data = message.data
    val link = VoiceLink.entries.firstOrNull { it.name == data.getString("link") } ?: VoiceLink.OFF
    status = RoomVoiceState(data.getBoolean("available"), link, data.getBoolean("talking"),
      data.getBoolean("requested"), data.getStringArrayList("speakers").orEmpty())
    render()
    true
  })

  init {
    route.setOnClickListener { audioRoute() }
    fun showKey() { assign.text=activity.getString(R.string.bindptt)+if(code>0) " · "+KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_BUTTON_") else "" }
    showKey()
    assign.setOnClickListener {
      releaseHold()
      android.app.AlertDialog.Builder(activity).setMessage(R.string.ptt_press)
        .setNegativeButton(android.R.string.cancel,null)
        .setOnKeyListener { dialog,key,event ->
          if(key!=KeyEvent.KEYCODE_BACK && (!KeyEvent.isGamepadButton(key) ||
            !com.rfandango.haku_x.data.Controllers.isGameController(event.device))) false else {
            if(event.action==KeyEvent.ACTION_UP && !event.isCanceled) {
              code=if(key==KeyEvent.KEYCODE_BACK) -1 else key
              options.edit().putInt("ptt",code).apply()
              showKey()
              dialog.dismiss()
            }
            true
          }
        }.show()
    }
    panel.addView(label)
    controls.forEach { button ->
      button.isFocusableInTouchMode = true
      panel.addView(button)
    }
    header.setOnClickListener { toggle() }
    listen.setOnClickListener { send(RoomVoiceBridge.LISTEN, status.link == VoiceLink.OFF) }
    mic.setOnClickListener {
      if (status.requested) stopTalking() else startTalking(hold = false)
    }
    ptt.setOnTouchListener { button, event ->
      if (!button.isEnabled) return@setOnTouchListener false
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          touchOwner = event.getPointerId(0)
          startTalking(hold = true)
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releaseHold()
        MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == touchOwner) releaseHold()
      }
      true
    }
    ptt.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) releaseHold() }
  }

  fun bind(binder: IBinder) {
    if(!listening && android.os.Build.VERSION.SDK_INT>=31) {
      listening=true
      audioManager.registerAudioDeviceCallback(devices,Handler(Looper.getMainLooper()))
      refreshRoute()
    }
    peer = Messenger(binder)
    send(RoomVoiceBridge.OBSERVE, reply = observer)
  }

  fun disconnected() {
    dispose()
    peer = null
    stopTalking()
    status = RoomVoiceState()
    render()
  }

  fun expand() {
    if (!available) return
    panel.visibility = View.VISIBLE
    listen.requestFocus()
  }

  fun toggle() {
    if (panel.visibility == View.VISIBLE) collapse() else expand()
  }

  fun stopTalking() {
    held = false
    touchOwner = null
    controllerOwner = null
    ownerKey=null
    send(RoomVoiceBridge.TALK, false)
  }

  fun controllerRemoved(id: Int) {
    hats.remove(id)
    if (controllerOwner == id) releaseHold()
  }

  fun handleController(event: KeyEvent): Boolean {
    // Route the matching release first, even if the overlay or the binding changed.
    if(controllerOwner==event.deviceId && event.keyCode==ownerKey) {
      if(event.action==KeyEvent.ACTION_UP || event.isCanceled) releaseHold()
      return true
    }
    if (event.keyCode==code && available && panel.visibility!=View.VISIBLE && status.link==VoiceLink.READY) {
      if(event.action==KeyEvent.ACTION_DOWN && !event.isCanceled && event.repeatCount==0 && controllerOwner==null) {
        ownerKey=event.keyCode
        controllerOwner=event.deviceId
        startTalking(true)
      } else if((event.action==KeyEvent.ACTION_UP || event.isCanceled) && controllerOwner==event.deviceId) releaseHold()
      return true
    }
    if (panel.visibility != View.VISIBLE) return false
    val focus = panel.findFocus()?.takeIf(View::isEnabled) ?: listen
    val active = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
    when (event.keyCode) {
      KeyEvent.KEYCODE_BUTTON_B -> if (event.action == KeyEvent.ACTION_UP) collapse()
      KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
        if (focus === ptt) {
          if (active && controllerOwner==null) {
            ownerKey=event.keyCode
            controllerOwner = event.deviceId
            startTalking(hold = true)
          }
          if (event.action == KeyEvent.ACTION_UP && event.deviceId == controllerOwner) releaseHold()
        } else if (active) focus.performClick()
      }
      KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP -> if (active) {
        moveFocus(if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1)
      }
      else -> return false
    }
    return true
  }

  fun handleHat(event: MotionEvent): Boolean {
    if (panel.visibility != View.VISIBLE || event.actionMasked != MotionEvent.ACTION_MOVE) return false
    val previous = hats[event.deviceId] ?: 0
    val axis = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
    val direction = when {
      axis > 0.5f -> 1
      axis < -0.5f -> -1
      else -> 0
    }
    if (direction == 0) {
      hats.remove(event.deviceId)
      return previous != 0
    }
    hats[event.deviceId] = direction
    if (direction != previous) moveFocus(direction)
    return true
  }

  private fun moveFocus(step: Int) {
    val enabled = controls.filter(View::isEnabled)
    val focus = panel.findFocus()
    val current = enabled.indexOfFirst { it === focus }.coerceAtLeast(0)
    enabled[(current + step).coerceIn(0, enabled.lastIndex)].requestFocus()
  }

  fun permissionResult(granted: Boolean) {
    label.setText(if (granted) R.string.room_voice_permission_ready else R.string.room_voice_mic_denied)
  }

  private fun collapse() {
    releaseHold()
    hats.clear()
    panel.clearFocus()
    panel.visibility = View.GONE
  }

  private fun render() {
    view.visibility = if (available) View.VISIBLE else View.GONE
    if (!available) collapse()
    if(status.link!=VoiceLink.READY) { if(held) releaseHold(); clearRoute() }
    label.text = status.speakingLabel(activity) ?: activity.getString(status.link.statusLabel())
    listen.setText(if (status.link == VoiceLink.OFF) R.string.room_voice_listen_on else R.string.room_voice_listen_off)
    mic.setText(if (status.requested) R.string.room_voice_mic_off else R.string.room_voice_mic_on)
    mic.isEnabled = status.link == VoiceLink.READY
    ptt.isEnabled = mic.isEnabled
    if (!mic.isEnabled && (mic.hasFocus() || ptt.hasFocus())) listen.requestFocus()
  }

  private fun startTalking(hold: Boolean) {
    if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_PERMISSION)
      return
    }
    held = hold
    send(RoomVoiceBridge.TALK, true)
  }

  fun releaseHold() {
    if (held) stopTalking()
    touchOwner = null
    controllerOwner = null
    ownerKey=null
  }

  private fun send(what: Int, enabled: Boolean = false, reply: Messenger? = null) {
    try {
      peer?.send(Message.obtain(null, what, if (enabled) 1 else 0, 0).also { it.replyTo = reply })
    } catch (_: RemoteException) {
      disconnected()
    }
  }

  companion object {
    const val MIC_PERMISSION = 6028
  }
}
