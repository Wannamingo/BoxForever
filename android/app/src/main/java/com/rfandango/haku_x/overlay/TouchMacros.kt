package com.rfandango.haku_x.overlay

import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.data.MAX_MACRO_BUTTONS
import org.json.JSONArray

internal object TouchMacros {
  const val MAX_BUTTONS = MAX_MACRO_BUTTONS
  val slots = ControlId.entries.filter { it.kind == ControlKind.MACRO }
  val buttons = listOf(
    Button.A, Button.B, Button.X, Button.Y, Button.LEFT_TRIGGER, Button.RIGHT_TRIGGER,
    Button.BLACK, Button.WHITE, Button.START, Button.BACK,
    Button.LEFT_STICK_BUTTON, Button.RIGHT_STICK_BUTTON,
    Button.DPAD_UP, Button.DPAD_DOWN, Button.DPAD_LEFT, Button.DPAD_RIGHT,
  )

  fun valid(pressed: Set<Button>) = pressed.size in 2..MAX_BUTTONS && buttons.containsAll(pressed)

  fun decode(array: JSONArray?): Set<Button>? = decodeButtons(array, 2..MAX_BUTTONS)

  fun decodeToggleButtons(array: JSONArray?): Set<Button>? = decodeButtons(array, 0..buttons.size)

  private fun decodeButtons(array: JSONArray?, allowedSize: IntRange): Set<Button>? {
    if (array == null || array.length() !in allowedSize) return null
    val pressed = mutableSetOf<Button>()
    for (index in 0 until array.length()) {
      val name = array.opt(index)
      val button = buttons.firstOrNull { it.name == name } ?: return null
      if (!pressed.add(button)) return null
    }
    return pressed
  }

  fun encode(pressed: Set<Button>) = JSONArray(buttons.filter(pressed::contains).map { it.name })

  fun label(pressed: Set<Button>) = buttons.filter(pressed::contains).joinToString("+") {
    when (it) {
      Button.LEFT_TRIGGER -> "LT"
      Button.RIGHT_TRIGGER -> "RT"
      Button.LEFT_STICK_BUTTON -> "L3"
      Button.RIGHT_STICK_BUTTON -> "R3"
      Button.DPAD_UP -> "↑"
      Button.DPAD_DOWN -> "↓"
      Button.DPAD_LEFT -> "←"
      Button.DPAD_RIGHT -> "→"
      else -> it.label
    }
  }

  fun defaultSpec(id: ControlId, width: Float, height: Float, opacity: Float): ControlSpec {
    val index = slots.indexOf(id)
    val x = width * if (index % 2 == 0) .40f else .60f
    val y = height * (.45f + (index / 2) * .14f)
    return ControlSpec(id, x, y, height * .057f, opacity = opacity)
  }
}
