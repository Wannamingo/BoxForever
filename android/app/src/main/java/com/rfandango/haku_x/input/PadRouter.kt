package com.rfandango.haku_x.input

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.rfandango.haku_x.data.Binding
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.GameSettingsProvider
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.ShoulderShortcuts
import com.rfandango.haku_x.data.ShoulderShortcutGate
import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.data.PadOut
import com.rfandango.haku_x.data.PadProfile
import com.rfandango.haku_x.data.PadState
import com.rfandango.haku_x.data.RumbleSafety

/**
 * The physical controllers in a game: each controller's events through its
 * mapping to the player it plays as (Controllers.Config.assign), and the
 * title's rumble back to that controller. The activity hands it every
 * gamepad event before SDL could see it; the core takes each player's state
 * (send) and gives back its rumble (rumbleOf: left << 16 | right).
 */
class PadRouter(
  private val context: Context,
  private val gameKey: String,
  private val send: (player: Int, out: PadOut) -> Unit,
  private val rumbleOf: (player: Int) -> Int,
  private val onLoupeStick: (x: Int, y: Int) -> Unit,
  private val shortcutsEnabled: () -> Boolean,
  private val onShortcut: (HotkeyAction, Int, Boolean) -> Unit,
) {
  private var config = Controllers.load(context)
  private var gameMappings: Map<String, PadProfile> = emptyMap()
  private val states = HashMap<Int, PadState>()
  private val profiles = HashMap<Int, PadProfile>()
  private val digitalPads = HashMap<Int, Boolean>()
  /** device id -> player */
  var assignment: Map<Int, Int> = emptyMap()
    private set
  private val out = PadOut()
  private var chords = emptyMap<HotkeyAction, Int>()
  private val chordGates = HashMap<Int, ShoulderShortcutGate>()

  fun reloadShortcuts() {
    cancelPending()
    chords = ExperienceStore(context).hotkeys(gameKey).filterValues { ShoulderShortcuts.valid(it) }
  }
  private val delay = android.os.Handler(android.os.Looper.getMainLooper())
  private var pending: Runnable? = null
  fun cancelPending() { pending?.let { delay.removeCallbacks(it) }; pending=null }
  private val keyboard = KeyboardPad()
  private val keyboardBindings = com.rfandango.haku_x.data.KeyboardBindings(context)
  private val physicalFirst = PadOut()
  private val combinedFirst = PadOut()
  private val loupeStick = LoupeStickCapture()
  private var keyboardLoupeDevice: Int? = null

  internal fun captureLoupe(deviceId: Int, fromKeyboard: Boolean = false): Boolean {
    if (fromKeyboard) {
      if (!loupeStick.capture(deviceId)) return false
      keyboardLoupeDevice = deviceId
      publishKeyboard()
      return true
    }
    val player = assignment[deviceId] ?: return false
    val device = InputDevice.getDevice(deviceId) ?: return false
    if (!loupeStick.capture(deviceId)) return false
    publish(deviceId, player, states.getOrPut(deviceId) { PadState() }, profile(device))
    return true
  }

  fun releaseLoupe(deviceId: Int) {
    loupeStick.release(deviceId)
  }

  private fun publish(id: Int, player: Int, state: PadState, profile: PadProfile) {
    state.compute(profile, out)
    if (loupeStick.owns(id)) onLoupeStick(out.lx, out.ly)
    if (loupeStick.blocks(id, out.lx, out.ly)) state.compute(profile, out, suppressLeftStick = true)
    val shortcut = if (chords.isEmpty()) null else chordGates.getOrPut(id) { ShoulderShortcutGate() }
      .update(out.analog, chords, shortcutsEnabled() && player == 0, out.buttons)
    if (shortcut != null && shortcut.suppressed != 0) {
      out.buttons = out.buttons and (shortcut.suppressed ushr 8).inv()
      for (index in out.analog.indices) {
        if (shortcut.suppressed and (1 shl index) != 0) out.analog[index] = 0
      }
    }
    publishOutput(player, out)
    shortcut?.action?.let { action ->
      val code = chords[action] ?: return@let
      if (action == HotkeyAction.EXIT_APP || action == HotkeyAction.EXIT_LIBRARY || !ShoulderShortcuts.long(code)) {
        onShortcut(action,id,shortcut.held)
      } else if (shortcut.held) {
        cancelPending()
        pending = Runnable {
          pending=null
          if (shortcutsEnabled() && assignment[id] == 0) onShortcut(action,id,true)
        }.also { delay.postDelayed(it,700) }
      } else if (pending != null) {
        cancelPending()
        val tap=ShoulderShortcuts.encode(ShoulderShortcuts.mask(code),false)
        if(shortcutsEnabled() && player==0) chords.entries.firstOrNull { it.value==tap && !it.key.held }
          ?.let { onShortcut(it.key,id,true) }
      } else if (action.held) onShortcut(action,id,false)
    }
  }

  private fun publishOutput(player: Int, output: PadOut) {
    if (player != 0) {
      send(player, output)
      return
    }
    physicalFirst.buttons = output.buttons
    output.analog.copyInto(physicalFirst.analog)
    physicalFirst.lx = output.lx
    physicalFirst.ly = output.ly
    physicalFirst.rx = output.rx
    physicalFirst.ry = output.ry
    publishKeyboard()
  }

  private fun publishKeyboard() {
    val captured = keyboardLoupeDevice
    val suppress = if (captured != null) {
      val (x, y) = keyboard.leftStick(captured)
      if (loupeStick.owns(captured)) onLoupeStick(x, y)
      loupeStick.blocks(captured, x, y).also { if (!it) keyboardLoupeDevice = null }
    } else false
    send(0, keyboard.merge(physicalFirst, combinedFirst, suppressLeftStick = suppress))
  }

  internal fun onKeyboard(event: KeyEvent, onShortcut: (HotkeyAction, Boolean) -> Unit): Boolean {
    if (!keyboard.onKey(event, onShortcut)) return false
    publishKeyboard()
    return true
  }

  fun reloadKeyboard() {
    releaseKeyboard()
    keyboard.reload(keyboardBindings.load(), GameSettingsProvider.keyboardBindings(context, gameKey))
  }

  fun releaseKeyboard() {
    if (keyboard.clear()) publishKeyboard()
  }

  /** The configuration again (the settings or the menu changed it). */
  fun reload() {
    reloadKeyboard()
    reloadShortcuts()
    config = Controllers.load(context)
    GameSettingsProvider.padProfiles(context, gameKey)?.let { gameMappings = it.activeMappings() }
    reassign()
  }

  fun releaseInputs() {
    cancelPending()
    states.clear()
    chordGates.clear()
    keyboard.clear()
    publishOutput(0, PadOut())
    for (p in assignment.values) if (p != 0) send(p, PadOut())
  }

  /** Controllers connected or gone: who plays as whom, and nothing from a player left without one. */
  fun reassign() {
    val devices = Controllers.connected()
    keyboard.retainConnected()
    assignment = config.assign(devices)
    profiles.clear()
    digitalPads.clear()
    motors.clear()
    val ids = devices.map { it.id }.toSet()
    states.keys.retainAll(ids)
    chordGates.keys.retainAll(ids)
    val keyboardDevice = keyboardLoupeDevice?.takeIf { InputDevice.getDevice(it) != null }
    loupeStick.retain(assignment.keys + listOfNotNull(keyboardDevice))
    keyboardLoupeDevice = keyboardDevice
    for (p in 0 until Controllers.PLAYERS) {
      if (p !in assignment.values) publishOutput(p, PadOut())
    }
    for ((id, p) in assignment) {
      val st = states[id]
      val d = InputDevice.getDevice(id)
      if (st == null || d == null) publishOutput(p, PadOut()) else publish(id, p, st, profile(d))
    }
  }

  private fun profile(d: InputDevice) = profiles.getOrPut(d.id) {
    gameMappings[Controllers.unitKey(d)] ?: config.profileFor(d)
  }

  fun menuMappingKey(d: InputDevice): String = profile(d).toString() + "|" + keyboard.menuMappingKey

  fun supportsMenuChord(event: KeyEvent): Boolean =
    digitalPads.getOrPut(event.deviceId) { Controllers.supportsMenuChord(event.device) }

  /** The key is a controller's that its mapping binds to an Xbox button. */
  fun bindsKey(e: KeyEvent): Boolean {
    val d = e.device ?: return false
    if (!Controllers.isGameController(d)) return false
    return profile(d).bindsKey(e.keyCode)
  }

  fun bindsMacroKey(e: KeyEvent): Boolean {
    val d = e.device ?: return false
    return Controllers.isGameController(d) && Binding.Key(e.keyCode) in profile(d).macros
  }

  fun releaseMacros() {
    for ((id, player) in assignment) {
      val device = InputDevice.getDevice(id) ?: continue
      val state = states[id] ?: continue
      val p = profile(device)
      if (state.releaseMacros(p)) publish(id, player, state, p)
    }
  }

  /** A controller's key: true when it is the controller's (the activity passes it on otherwise). */
  fun onKey(e: KeyEvent): Boolean {
    val d = e.device ?: return false
    if (!Controllers.isGameController(d)) return false
    val p = profile(d)
    val bound = p.bindsKey(e.keyCode)
    if (!bound && !KeyEvent.isGamepadButton(e.keyCode) && e.keyCode !in DPAD_KEYS) return false
    if (!bound && e.keyCode == KeyEvent.KEYCODE_BUTTON_MODE) return false     /* the menu's (the activity) */
    val st = states.getOrPut(d.id) { PadState() }
    if (st.onKey(e)) {
      assignment[d.id]?.let { publish(d.id, it, st, p) }
    }
    return true
  }

  /** A controller's sticks, triggers and hat. */
  fun onMotion(e: MotionEvent, onVirtualMenu: (() -> Unit)? = null): Boolean {
    val d = e.device ?: return false
    if ((e.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) return false
    if (e.actionMasked != MotionEvent.ACTION_MOVE) return false
    var openMenu = false
    val changed = if (onVirtualMenu != null) keyboard.onMotion(e) { openMenu = true } else false
    if (changed) publishKeyboard()
    if (openMenu) onVirtualMenu?.invoke()
    if (!Controllers.isGameController(d)) return changed
    val st = states.getOrPut(d.id) { PadState() }
    st.onMotion(e)
    keyboard.suppressMappedAxes(e, st.axes)
    assignment[d.id]?.let { publish(d.id, it, st, profile(d)) }
    return true
  }

  /** device id -> the levels last sent (left << 8 | right) and when */
  private val rumble = HashMap<Int, Int>()
  private val rumbleAt = HashMap<Int, Long>()
  /** device id -> whether it has motors of its own (asked once) */
  private val motors = HashMap<Int, Boolean>()

  private fun rumbleEnabled(d: InputDevice): Boolean {
    val p = profile(d)
    return p.rumbleStrength.isFinite() && p.rumbleStrength > 0f &&
      RumbleSafety.enabled(p.rumbleMode, Controllers.legacyGammaPad(d))
  }

  /**
   * The titles' rumble to the controllers playing (polled): each change of
   * level, and every 900 ms while it lasts (a vibration is asked for a second
   * at a time, as SDL's rumble was). A controller without motors (a
   * handheld's own controls, which Android reports as external USB, or a
   * clip-on) rumbles the device instead: the first player's such controller,
   * so that several don't share it.
   */
  fun pollRumble() {
    val now = SystemClock.uptimeMillis()
    var body = -1
    var bodyPlayer = Controllers.PLAYERS
    for ((id, p) in assignment) {
      if (p < bodyPlayer && InputDevice.getDevice(id)?.let { rumbleEnabled(it) && !hasMotors(it) } == true) {
        body = id
        bodyPlayer = p
      }
    }
    for ((id, p) in assignment) {
      val device = InputDevice.getDevice(id) ?: continue
      if (!rumbleEnabled(device)) continue
      val raw = rumbleOf(p)
      val strength = InputDevice.getDevice(id)?.let { profile(it).rumbleStrength }?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
      val r = level(((raw ushr 16) * strength).toInt()) shl 8 or level(((raw and 0xFFFF) * strength).toInt())
      val last = rumble[id] ?: 0
      if (r == last && (r == 0 || now - (rumbleAt[id] ?: 0) < 900)) continue
      rumble[id] = r
      rumbleAt[id] = now
      InputDevice.getDevice(id)?.let { vibrate(it, r ushr 8, r and 0xFF, id == body) }
    }
  }

  /** Every controller still, when the game goes away. */
  fun stopRumble() {
    for (id in rumble.keys) InputDevice.getDevice(id)?.let { vibrate(it, 0, 0, true) }
    rumble.clear()
  }

  private fun hasMotors(d: InputDevice): Boolean = motors.getOrPut(d.id) {
    try {
      if (Build.VERSION.SDK_INT >= 31) {
        d.vibratorManager.vibratorIds.isNotEmpty()
      } else {
        @Suppress("DEPRECATION")
        d.vibrator.hasVibrator()
      }
    } catch (_: Exception) {
      false
    }
  }

  /** A strength (0..65535) as a motor's amplitude, 0..255 (0 is off, as SDL's). */
  private fun level(v: Int) = (v * 255 + 32767) / 65535

  /*
   * A motor without amplitude control is on or off: on from a quarter of the
   * strength (else a title's faint engine rumble would be the motor's all).
   */
  private fun amplitude(v: Int, control: Boolean): Int = when {
    control -> v
    v >= ONOFF_MIN -> VibrationEffect.DEFAULT_AMPLITUDE
    else -> 0
  }

  /** One motor: the stronger of the two. */
  private fun vibrateOne(vib: Vibrator, left: Int, right: Int) {
    val a = amplitude(maxOf(left, right), vib.hasAmplitudeControl())
    if (a == 0) {
      vib.cancel()
      return
    }
    val e = VibrationEffect.createOneShot(1000, a)
    if (Build.VERSION.SDK_INT >= 33) {
      vib.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
    } else {
      @Suppress("DEPRECATION")
      vib.vibrate(e, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
    }
  }

  /** The device's own motor. */
  private fun bodyVibrator(): Vibrator? {
    val v = if (Build.VERSION.SDK_INT >= 31) {
      context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
      context.getSystemService(Vibrator::class.java)
    }
    return v?.takeIf { it.hasVibrator() }
  }

  /** A controller's rumble (levels): on its motors, or (body) on the device's when it has none. */
  private fun vibrate(d: InputDevice, left: Int, right: Int, body: Boolean) {
    /* Even cancel() reaches the faulty FF bridge. In OFF/blocked AUTO (or
     * at 0% strength), make no vibrator calls, including stopRumble().
     * Any already-issued one-shot expires without being renewed. */
    if (!rumbleEnabled(d)) return
    try {
      if (!hasMotors(d)) {
        if (body) bodyVibrator()?.let { vibrateOne(it, left, right) }
        return
      }
      if (Build.VERSION.SDK_INT < 31) {
        @Suppress("DEPRECATION")
        vibrateOne(d.vibrator, left, right)
        return
      }
      val vm = d.vibratorManager
      val ids = vm.vibratorIds
      val c = CombinedVibration.startParallel()
      var any = false
      /* two motors: the left (heavy) and the right (light) as the Duke's */
      for ((i, vid) in ids.withIndex()) {
        val v = if (ids.size >= 2) (if (i == 0) left else right) else maxOf(left, right)
        val a = amplitude(v, vm.getVibrator(vid).hasAmplitudeControl())
        if (a == 0) continue
        c.addVibrator(vid, VibrationEffect.createOneShot(1000, a))
        any = true
      }
      when {
        !any -> vm.cancel()
        Build.VERSION.SDK_INT >= 33 ->
          vm.vibrate(c.combine(), VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
        else -> vm.vibrate(c.combine())
      }
    } catch (_: Exception) {
      /* a controller gone meanwhile, or one that refuses: no rumble */
    }
  }

  companion object {
    private val DPAD_KEYS = setOf(
      KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
      KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK,
    )
    /** The level (of 255) from which an on/off motor is on. */
    private const val ONOFF_MIN = 64
  }
}
