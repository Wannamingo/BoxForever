package com.rfandango.haku_x

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeLightGun
import com.rfandango.haku_x.OnScreenController.Button as OverlayButton
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.GyroscopeMode
import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.input.KeyboardPad
import com.rfandango.haku_x.input.PadRouter
import com.rfandango.haku_x.online.GameRoomVoice

/** Return false for unhandled events so the Activity can fall through to SDL exactly once. */
internal class InputRouter(
  private val pads: () -> PadRouter?,
  private val commands: () -> GameExperience,
  private val voiceSource: () -> GameRoomVoice?,
  private val hardwareMenu: (Int) -> Unit,
  private val onBack: (Boolean) -> Unit,
  private val runHotkey: (HotkeyAction) -> Unit,
  private val heldHotkey: (HotkeyAction, Int, Boolean, Boolean) -> Unit,
  private val keyboardChanged: () -> Unit,
  private val cancelTrial: () -> Unit,
) {
  private val router get() = pads()
  private val gameRoomVoice get() = voiceSource()
  private val experience get() = commands()
  var keyboardUsed: Int? = null
    private set

  fun restoreKeyboard(id: Int?) {
    keyboardUsed = id?.takeIf { it >= 0 && KeyboardPad.isPhysicalKeyboard(InputDevice.getDevice(it)) }
  }

  fun removed(deviceId: Int) {
    if (keyboardUsed == deviceId) keyboardUsed = null
    gameRoomVoice?.controllerRemoved(deviceId)
    experience.forgetKeys(deviceId)
  }

  /*
   * Legacy Android can inject KEYCODE_BACK for navigation gestures. Keep real
   * keys ahead of SDL, including handheld Back keys and Xbox Back bindings.
   */
  fun key(event: KeyEvent, trial: Boolean, editing: Boolean, menuDialogs: Int): Boolean {
    if(trial) {
      if(event.action==KeyEvent.ACTION_UP && event.keyCode in listOf(KeyEvent.KEYCODE_BACK,KeyEvent.KEYCODE_BUTTON_B)) cancelTrial()
      return true
    }
    val padRouter = router
    if (Controllers.isGameController(event.device) && (padRouter?.assignment?.get(event.deviceId) ?: 0)!=0 &&
      !editing && menuDialogs==0) return padRouter?.onKey(event)==true
    if (!editing && menuDialogs == 0 && Controllers.isGameController(event.device) &&
      gameRoomVoice?.handleController(event) == true) return true
    if (!editing && menuDialogs == 0) {
      if (event.action == KeyEvent.ACTION_DOWN && !event.isCanceled && event.repeatCount == 0 &&
        keyboardUsed != event.deviceId && KeyboardPad.isKeyboard(event) && KeyboardPad.isPhysicalKeyboard(event.device)) {
        keyboardUsed = event.deviceId
        keyboardChanged()
      }
      if (padRouter?.onKeyboard(event) { action, held ->
        if (action.held) heldHotkey(action, event.deviceId, held, KeyboardPad.isKeyboard(event))
        else if (action == HotkeyAction.MENU) hardwareMenu(event.deviceId) else runHotkey(action)
      } == true) return true
      val gamepad = Controllers.isGameController(event.device) || padRouter?.supportsMenuChord(event) == true
      val direct = experience.directShortcutKey(event, gamepad)
      if (direct != null &&
        experience.onKey(event, directKey = direct, gamepad = gamepad) {
          padRouter?.onKey(it)
        }) return true
      if (padRouter?.bindsMacroKey(event) == true && padRouter.onKey(event)) return true
      if (gamepad && experience.onKey(event) { padRouter?.onKey(it) }) return true
    }
    if (event.keyCode == KeyEvent.KEYCODE_BACK && router?.bindsKey(event) != true) {
      if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
        val virtualNavigation = event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD &&
          (event.flags and KeyEvent.FLAG_VIRTUAL_HARD_KEY) != 0
        onBack(!virtualNavigation)
      }
      return true
    }
    /* A controller's keys go to its player through its mapping, before SDL
     * (which reads none with the router); its guide button, unbound, opens
     * the menu. */
    if (!editing && router?.onKey(event) == true) {
      return true
    }
    if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && Controllers.isGameController(event.device)) {
      if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
        val voice = gameRoomVoice?.takeIf { it.available }
        if (voice != null && event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) {
          voice.toggle()
        } else {
          hardwareMenu(event.deviceId)
        }
      }
      return true
    }
    return false
  }

  /* A controller's sticks, triggers and hat, likewise. */
  fun motion(event: MotionEvent, trial: Boolean, editing: Boolean, menuDialogs: Int): Boolean {
    if(trial) return true
    if (!editing && menuDialogs == 0 && Controllers.isGameController(event.device) &&
      gameRoomVoice?.handleHat(event) == true) return true
    if (!editing && router?.onMotion(event, if (menuDialogs == 0) ({ hardwareMenu(event.deviceId) }) else null) == true) {
      return true
    }
    return false
  }

  private var gunPointer = -1
  private val gunLocation = IntArray(2)

  fun clearGun() {
    gunPointer = -1
    nativeLightGun(GUN_CLEAR, 0f, 0f)
  }

  fun touch(event: MotionEvent, surface: View?, gunButtons: View?): Boolean {
    if (surface == null) return false
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        gunButtons?.takeIf { it.isShown }?.let { row ->
          row.getLocationOnScreen(gunLocation)
          if (event.rawX >= gunLocation[0] && event.rawX < gunLocation[0] + row.width &&
              event.rawY >= gunLocation[1] && event.rawY < gunLocation[1] + row.height) {
            return false
          }
        }
        gunPointer = event.getPointerId(0)
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
        if (gunPointer == -1) return false
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.getPointerId(event.actionIndex) == gunPointer) {
          gunPointer = -1
          nativeLightGun(if (event.actionMasked == MotionEvent.ACTION_CANCEL) GUN_CLEAR else GUN_RELEASE, 0f, 0f)
        }
        return true
      }
    }
    val index = event.findPointerIndex(gunPointer)
    if (index < 0) return false
    if (surface.width > 0 && surface.height > 0) {
      surface.getLocationInWindow(gunLocation)
      nativeLightGun(GUN_AIM, (event.getX(index) - gunLocation[0]) / surface.width,
        (event.getY(index) - gunLocation[1]) / surface.height)
    }
    return true
  }

  /** The on-screen controller's whole state, sent to the core on every change. */
  fun interface OverlaySink {
    fun send(buttons: Int, analog: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float)
  }

  class OverlayBridge(private val sink: OverlaySink) : OnScreenController.ControllerListener {
    private var buttons = 0
    private var analog = 0
    private var lx = 0f
    private var ly = 0f
    private var rx = 0f
    private var ry = 0f
    private var held = emptySet<OverlayButton>()
    private var gyroMode = GyroscopeMode.OFF
    private var gx = 0f
    private var gy = 0f

    fun setGyroscope(mode: GyroscopeMode, x: Float, y: Float) {
      if (gyroMode == mode && gx == x && gy == y) return
      gyroMode = mode
      gx = x
      gy = y
      send()
    }

    override fun onButtonsChanged(pressed: Set<OverlayButton>) {
      held = pressed
      buttons = 0
      analog = 0
      for (button in pressed) {
        buttons = buttons or when (button) {
          OverlayButton.DPAD_UP -> PAD_UP
          OverlayButton.DPAD_DOWN -> PAD_DOWN
          OverlayButton.DPAD_LEFT -> PAD_LEFT
          OverlayButton.DPAD_RIGHT -> PAD_RIGHT
          OverlayButton.START -> PAD_START
          OverlayButton.BACK -> PAD_BACK
          OverlayButton.LEFT_STICK_BUTTON -> PAD_LTHUMB
          OverlayButton.RIGHT_STICK_BUTTON -> PAD_RTHUMB
          else -> 0
        }
        analog = analog or when (button) {
          OverlayButton.A -> 1 shl 0
          OverlayButton.B -> 1 shl 1
          OverlayButton.X -> 1 shl 2
          OverlayButton.Y -> 1 shl 3
          OverlayButton.BLACK -> 1 shl 4
          OverlayButton.WHITE -> 1 shl 5
          else -> 0
        }
      }
      send()
    }

    override fun onStickMoved(stick: OnScreenController.Stick, x: Float, y: Float) {
      if (stick == OnScreenController.Stick.LEFT) { lx = x; ly = y } else { rx = x; ry = y }
      send()
    }

    private fun send() {
      val steer = gyroMode == GyroscopeMode.STEERING && lx == 0f && ly == 0f
      val aim = gyroMode == GyroscopeMode.AIMING && rx == 0f && ry == 0f
      sink.send(buttons, analog, if (steer) gx else lx,
        vertical(OverlayButton.LEFT_STICK_UP, OverlayButton.LEFT_STICK_DOWN, ly),
        if (aim) gx else rx, vertical(OverlayButton.RIGHT_STICK_UP, OverlayButton.RIGHT_STICK_DOWN, if (aim) gy else ry),
        if (OverlayButton.LEFT_TRIGGER in held) 1f else 0f, if (OverlayButton.RIGHT_TRIGGER in held) 1f else 0f)
    }

    private fun vertical(up: OverlayButton, down: OverlayButton, axis: Float): Float = when {
      up in held && down in held -> 0f
      up in held -> -1f
      down in held -> 1f
      else -> axis
    }
  }

  private companion object {
    /* native/dev/usb.h NC_PAD_* */
    private const val PAD_UP = 0x01
    private const val PAD_DOWN = 0x02
    private const val PAD_LEFT = 0x04
    private const val PAD_RIGHT = 0x08
    private const val PAD_START = 0x10
    private const val PAD_BACK = 0x20
    private const val PAD_LTHUMB = 0x40
    private const val PAD_RTHUMB = 0x80
    private const val GUN_CLEAR = 0
    private const val GUN_RELEASE = 1
    private const val GUN_AIM = 2
  }
}
