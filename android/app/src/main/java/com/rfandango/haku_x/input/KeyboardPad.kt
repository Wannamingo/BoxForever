package com.rfandango.haku_x.input

import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.MotionEvent
import com.rfandango.haku_x.data.Binding
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.PadOut
import com.rfandango.haku_x.data.VirtualPadButton
import com.rfandango.haku_x.data.XInput
import com.rfandango.haku_x.data.XInput.*

internal class KeyboardPad {
  private val held = mutableSetOf<Pair<Int, Int>>()
  private var byKey = actions.associateBy { VirtualPadButton(it) }
  private var byAxis = emptyMap<String?, List<Pair<Binding.Axis, Int>>>()

  fun reload(bindings: Map<Int, VirtualPadButton>) {
    byKey = actions.mapNotNull { action ->
      val key = bindings[action] ?: VirtualPadButton(action)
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

  fun opensMenu(event: KeyEvent): Boolean = action(event) == KEYCODE_ESCAPE

  fun onKey(event: KeyEvent): Boolean {
    val code = action(event) ?: return false
    if (code == KEYCODE_ESCAPE) return false
    val key = event.deviceId to code
    return when (event.action) {
      ACTION_DOWN -> { if (!event.isCanceled) held.add(key); true }
      ACTION_UP -> { held.remove(key); true }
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

  fun merge(physical: PadOut, result: PadOut): PadOut {
    result.buttons = physical.buttons
    physical.analog.copyInto(result.analog)
    if (held.isNotEmpty()) for ((_, code) in held) {
      val input = buttons[code] ?: continue
      val digital = PadOut.DIGITAL[input]
      if (digital != null) result.buttons = result.buttons or digital
      else result.analog[PadOut.ANALOG.indexOf(input)] = 255
    }
    result.lx = axis(KEYCODE_A, KEYCODE_D, physical.lx)
    result.ly = axis(KEYCODE_S, KEYCODE_W, physical.ly)
    result.rx = axis(KEYCODE_J, KEYCODE_L, physical.rx)
    result.ry = axis(KEYCODE_K, KEYCODE_I, physical.ry)
    return result
  }

  private fun axis(negative: Int, positive: Int, physical: Int): Int {
    val neg = held.any { it.second == negative }
    val pos = held.any { it.second == positive }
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
    val actions = buttons.keys + sticks + KEYCODE_ESCAPE
  }
}
