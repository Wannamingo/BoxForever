package com.rfandango.haku_x.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.MotionEvent
import com.rfandango.haku_x.data.Binding
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.data.PadOut
import com.rfandango.haku_x.data.VirtualPadButton
import com.rfandango.haku_x.data.XInput
import com.rfandango.haku_x.data.XInput.*

internal class KeyboardPad {
  private val held = mutableSetOf<Pair<Int, Int>>()
  private var byKey = emptyMap<VirtualPadButton, Int>()
  internal val menuMappingKey get() = byKey.toString()
  private var byAxis = emptyMap<String?, List<Pair<Binding.Axis, Int>>>()

  fun reload(global: Map<Int, VirtualPadButton>, local: Map<Int, VirtualPadButton>) {
    byKey = effectiveBindings(global, local).entries.mapNotNull { (action, key) ->
      if (key.binding == null) null else key to action
    }.toMap()
    byAxis = byKey.entries.mapNotNull { (source, action) ->
      (source.binding as? Binding.Axis)?.let { source.device to (it to action) }
    }.groupBy({ it.first }, { it.second })
  }

  private fun action(event: KeyEvent): Int? {
    val button = source(event) ?: return null
    return byKey[button] ?: if (isKeyboard(event)) byKey[VirtualPadButton(event.keyCode)] else null
  }

  fun onKey(event: KeyEvent, onShortcut: (HotkeyAction, Boolean) -> Unit): Boolean {
    val code = action(event) ?: return false
    val shortcut = shortcuts[code]
    val key = event.deviceId to code
    return when (event.action) {
      ACTION_DOWN -> {
        if (!event.isCanceled && event.repeatCount == 0 && held.add(key) && shortcut?.held == true) {
          onShortcut(shortcut, true)
        }
        true
      }
      ACTION_UP -> {
        if (held.remove(key) && shortcut != null && (shortcut.held || !event.isCanceled)) {
          onShortcut(shortcut, false)
        }
        true
      }
      else -> false
    }
  }

  fun onMotion(event: MotionEvent, onMenu: () -> Unit): Boolean {
    val sources = byAxis[event.device?.descriptor] ?: return false
    var changed = false
    for ((axis, action) in sources) {
      val key = event.deviceId to action
      val down = axisTravel(event, axis.axis) * axis.dir >= 0.6f
      if (down && held.add(key)) {
        changed = true
        if (action == KEYCODE_ESCAPE) onMenu()
      } else if (!down && held.remove(key)) changed = true
    }
    return changed
  }

  fun suppressMappedAxes(event: MotionEvent, axes: FloatArray) {
    for ((axis, _) in byAxis[event.device?.descriptor].orEmpty()) {
      if (axis.axis in axes.indices && axes[axis.axis] * axis.dir > 0f) axes[axis.axis] = 0f
    }
  }

  fun clear(): Boolean {
    if (held.isEmpty()) return false
    held.clear()
    return true
  }

  fun retainConnected() {
    held.removeAll { (device, _) -> InputDevice.getDevice(device) == null }
  }

  fun leftStick(deviceId: Int): Pair<Int, Int> =
    axis(KEYCODE_A, KEYCODE_D, 0, deviceId) to axis(KEYCODE_S, KEYCODE_W, 0, deviceId)

  fun merge(physical: PadOut, result: PadOut, suppressLeftStick: Boolean = false): PadOut {
    result.buttons = physical.buttons
    physical.analog.copyInto(result.analog)
    if (held.isNotEmpty()) for ((_, code) in held) {
      val input = buttons[code] ?: continue
      val digital = PadOut.DIGITAL[input]
      if (digital != null) result.buttons = result.buttons or digital
      else result.analog[PadOut.ANALOG.indexOf(input)] = 255
    }
    result.lx = if (suppressLeftStick) physical.lx else axis(KEYCODE_A, KEYCODE_D, physical.lx)
    result.ly = if (suppressLeftStick) physical.ly else axis(KEYCODE_S, KEYCODE_W, physical.ly)
    result.rx = axis(KEYCODE_J, KEYCODE_L, physical.rx)
    result.ry = axis(KEYCODE_K, KEYCODE_I, physical.ry)
    return result
  }

  private fun axis(negative: Int, positive: Int, physical: Int, deviceId: Int? = null): Int {
    val neg = held.any { it.second == negative && (deviceId == null || it.first == deviceId) }
    val pos = held.any { it.second == positive && (deviceId == null || it.first == deviceId) }
    return when {
      neg && pos -> 0
      neg -> -32767
      pos -> 32767
      else -> physical
    }
  }

  companion object {
    fun isKeyboard(event: KeyEvent): Boolean =
      event.isFromSource(InputDevice.SOURCE_KEYBOARD) && !Controllers.isGameController(event.device) &&
        event.flags and FLAG_SOFT_KEYBOARD == 0

    fun isPhysicalKeyboard(device: InputDevice?): Boolean =
      device != null && !device.isVirtual && device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
        device.supportsSource(InputDevice.SOURCE_KEYBOARD) && !Controllers.isGameController(device)

    fun source(event: KeyEvent): VirtualPadButton? {
      if (event.keyCode == KEYCODE_UNKNOWN || event.isSystem && event.keyCode != KEYCODE_BACK) return null
      val device = event.device
      if (isKeyboard(event) && (device == null || device.isVirtual || !device.isExternal)) {
        return VirtualPadButton(event.keyCode)
      }
      if (device != null && (isKeyboard(event) || Controllers.isGameController(device) || device.isExternal)) {
        return VirtualPadButton(event.keyCode, device.descriptor)
      }
      return null
    }

    fun axisTravel(event: MotionEvent, axis: Int): Float {
      val raw = event.getAxisValue(axis)
      val range = event.device?.getMotionRange(axis, event.source) ?: return raw
      val neutral = when (axis) {
        MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS -> range.min
        else -> 0f
      }
      val span = if (raw >= neutral) range.max - neutral else neutral - range.min
      return if (span > 0f) (raw - neutral) / span else 0f
    }

    fun axisSource(event: MotionEvent): VirtualPadButton? {
      val device = event.device ?: return null
      if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE) return null
      val axis = device.motionRanges.asSequence().filter { it.source == event.source }
        .maxByOrNull { kotlin.math.abs(axisTravel(event, it.axis)) }?.axis ?: return null
      val value = axisTravel(event, axis)
      if (kotlin.math.abs(value) < 0.6f) return null
      return VirtualPadButton(Binding.Axis(axis, if (value < 0) -1 else 1), device.descriptor)
    }

    val buttons: Map<Int, XInput> = mapOf(
      KEYCODE_DPAD_UP to DPAD_UP, KEYCODE_DPAD_DOWN to DPAD_DOWN,
      KEYCODE_DPAD_LEFT to DPAD_LEFT, KEYCODE_DPAD_RIGHT to DPAD_RIGHT,
      KEYCODE_ENTER to A, KEYCODE_DEL to B,
      KEYCODE_U to X, KEYCODE_O to Y, KEYCODE_C to BLACK, KEYCODE_Z to WHITE,
      KEYCODE_P to START, KEYCODE_TAB to BACK,
      KEYCODE_1 to LTHUMB, KEYCODE_2 to RTHUMB, KEYCODE_Q to LT, KEYCODE_E to RT,
    )
    private val sticks = setOf(KEYCODE_W, KEYCODE_A, KEYCODE_S, KEYCODE_D, KEYCODE_I, KEYCODE_J, KEYCODE_K, KEYCODE_L)
    // Stable IDs in existing keyboard-bindings.json and per-game overrides. Positive IDs
    // are the original Xbox inputs and their built-in keyboard defaults.
    val shortcuts = linkedMapOf(
      KEYCODE_ESCAPE to HotkeyAction.MENU,
      -1 to HotkeyAction.QUICK_SAVE,
      -2 to HotkeyAction.QUICK_LOAD,
      -3 to HotkeyAction.SAVE_MENU,
      -4 to HotkeyAction.LOAD_MENU,
      -5 to HotkeyAction.SCREENSHOT,
      -6 to HotkeyAction.SAVE_VIDEO_REPLAY,
      -7 to HotkeyAction.REWIND_BACK,
      -8 to HotkeyAction.REWIND_FORWARD,
      -9 to HotkeyAction.LOUPE,
      -10 to HotkeyAction.MOVIE_ASPECT,
      -11 to HotkeyAction.EXIT_LIBRARY,
      -12 to HotkeyAction.EXIT_APP,
    )
    val actions = buttons.keys + sticks + shortcuts.keys

    fun effectiveBindings(
      global: Map<Int, VirtualPadButton>,
      local: Map<Int, VirtualPadButton> = emptyMap(),
    ): Map<Int, VirtualPadButton> {
      val bindings = actions.associateWith { action ->
        local[action] ?: global[action] ?: if (action > 0) VirtualPadButton(action) else VirtualPadButton(null)
      }
      // A game override keeps its source even if the global profile later assigns
      // that same source to an inherited row. Show the suppressed row as unbound.
      val used = mutableSetOf<VirtualPadButton>()
      return (actions.filter { it in local } + actions.filter { it in global && it !in local } +
        actions.filter { it !in global && it !in local }).associateWith { action ->
        val source = bindings.getValue(action)
        when {
          source.binding == null -> source
          action < 0 && source.binding !is Binding.Key -> VirtualPadButton(null)
          used.add(source) -> source
          else -> VirtualPadButton(null)
        }
      }
    }
  }
}
