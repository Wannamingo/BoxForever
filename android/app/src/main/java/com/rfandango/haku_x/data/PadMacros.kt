package com.rfandango.haku_x.data

import android.view.MotionEvent
import org.json.JSONArray

internal const val MAX_MACRO_BUTTONS = 4

internal object PadMacros {
  const val MAX_BINDINGS = 16
  val buttons = XInput.entries.filterNot(XInput::stick)

  fun valid(outputs: Set<XInput>) = outputs.size in 2..MAX_MACRO_BUTTONS && buttons.containsAll(outputs)

  fun validSource(source: Binding) = when (source) {
    is Binding.Key -> source.code in 1..1000
    is Binding.Axis -> source.axis in 0..MotionEvent.AXIS_GENERIC_16 && (source.dir == -1 || source.dir == 1)
  }

  fun decode(source: String, array: JSONArray?): Pair<Binding, Set<XInput>>? {
    val binding = Binding.decode(source)?.takeIf { validSource(it) && it.encode() == source } ?: return null
    if (array == null || array.length() !in 2..MAX_MACRO_BUTTONS) return null
    val outputs = mutableSetOf<XInput>()
    for (index in 0 until array.length()) {
      val name = array.opt(index)
      val input = buttons.firstOrNull { it.name == name } ?: return null
      if (!outputs.add(input)) return null
    }
    return binding to outputs
  }

  fun encode(outputs: Set<XInput>) = JSONArray(buttons.filter(outputs::contains).map(XInput::name))
}
