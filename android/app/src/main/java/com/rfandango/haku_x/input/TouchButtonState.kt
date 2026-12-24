package com.rfandango.haku_x.input

import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.overlay.ControlId

/** Publish a single pad state per change, including chords and overlapping touches. */
internal class TouchButtonState(private val send: (Set<Button>) -> Unit) {
  private val sources = mutableMapOf<ControlId, Set<Button>>()
  private val momentary = mutableMapOf<Int, Set<Button>>()
  private val latched = mutableSetOf<Button>()
  private var toggleButtons = emptySet<Button>()
  private var active = emptySet<Button>()

  fun isLatched(button: Button): Boolean = button in latched
  val latchHash: Int get() = latched.hashCode()

  fun replace(source: ControlId, buttons: Set<Button>, toggle: Set<Button> = emptySet(), latchNew: Boolean = true) {
    if (latchNew && toggle.isNotEmpty()) {
      val newlyPressed = (buttons - sources[source].orEmpty()).intersect(toggle)
      if (newlyPressed.isNotEmpty()) {
        if (latched.containsAll(newlyPressed)) latched.removeAll(newlyPressed)
        else latched.addAll(newlyPressed)
      }
    }
    if (buttons.isEmpty()) sources.remove(source) else sources[source] = buttons
    publishHeld(toggle)
  }

  fun replaceMomentary(source: Int, buttons: Set<Button>) {
    if (buttons.isEmpty()) momentary.remove(source) else momentary[source] = buttons
    publishHeld(toggleButtons)
  }

  private fun publishHeld(toggle: Set<Button>) {
    toggleButtons = toggle
    val next = latched.toMutableSet()
    for (held in sources.values) for (button in held) {
      if (button !in toggle) next.add(button)
    }
    for (held in momentary.values) next.addAll(held)
    publish(next)
  }

  private fun publish(next: Set<Button>) {
    if (next != active) {
      active = next
      send(next)
    }
  }

  fun clearTouches() {
    sources.clear()
    momentary.clear()
    publish(latched.toSet())
  }

  fun clear() {
    latched.clear()
    clearTouches()
  }
}
