package com.rfandango.haku_x.input

import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.overlay.ControlId

/** Publish a single pad state per change, including chords and overlapping touches. */
internal class TouchButtonState(private val send: (Set<Button>) -> Unit) {
  private val sources = mutableMapOf<ControlId, Set<Button>>()
  private var active = emptySet<Button>()

  fun replace(source: ControlId, buttons: Set<Button>) {
    if (buttons.isEmpty()) sources.remove(source) else sources[source] = buttons
    val next = sources.values.flatten().toSet()
    if (next != active) {
      active = next
      send(next)
    }
  }

  fun clear() {
    sources.clear()
    if (active.isEmpty()) return
    active = emptySet()
    send(active)
  }
}
