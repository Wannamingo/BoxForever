package com.rfandango.haku_x.data

import com.rfandango.haku_x.OnScreenController.Button

/** Unassigned overrides use the original Xbox button for that position. */
internal data class RacingBindings private constructor(private val overrides: Map<Button, Button>) {
  operator fun get(source: Button): Button = overrides[source] ?: source

  fun withButton(source: Button, target: Button): RacingBindings {
    require(source in sources)
    return RacingBindings(if (source == target) overrides - source else overrides + (source to target))
  }

  fun encode(): String = sources.filter(overrides::containsKey)
    .joinToString(",") { source -> "${source.name}=${get(source).name}" }

  companion object {
    val DEFAULT = RacingBindings(emptyMap())
    val sources = listOf(
      Button.RIGHT_TRIGGER, Button.LEFT_TRIGGER,
      Button.A, Button.B, Button.X, Button.Y, Button.START, Button.BACK,
      Button.BLACK, Button.WHITE, Button.LEFT_STICK_BUTTON, Button.RIGHT_STICK_BUTTON,
      Button.DPAD_UP, Button.DPAD_DOWN, Button.DPAD_LEFT, Button.DPAD_RIGHT,
    )
    val targets = sources + listOf(
      Button.LEFT_STICK_UP, Button.LEFT_STICK_DOWN, Button.RIGHT_STICK_UP, Button.RIGHT_STICK_DOWN,
    )

    fun parse(value: String): RacingBindings? {
      if (value.isEmpty()) return DEFAULT
      if (value.length > 1024) return null
      val entries = mutableMapOf<Button, Button>()
      for (entry in value.split(',')) {
        val source = sources.firstOrNull { it.name == entry.substringBefore('=') } ?: return null
        val target = targets.firstOrNull { it.name == entry.substringAfter('=', "") } ?: return null
        if (entries.put(source, target) != null) return null
      }
      return RacingBindings(entries.filter { (source, target) -> source != target })
    }

    fun fromStored(value: String?): RacingBindings = value?.let(::parse) ?: DEFAULT
  }
}

/** A mapped Xbox button stays down until all its on-screen sources are released. */
internal class RacingButtonState(private val send: (Button, Boolean) -> Unit) {
  private val held = mutableSetOf<Button>()
  private val active = mutableSetOf<Button>()

  fun replace(source: Button, down: Boolean, bindings: RacingBindings) {
    if (down) held.add(source) else held.remove(source)
    update(bindings)
  }

  fun replaceDpad(directions: Set<Button>, bindings: RacingBindings) {
    held.removeAll(DPAD)
    held.addAll(directions)
    update(bindings)
  }

  private fun update(bindings: RacingBindings) {
    val next = held.mapTo(mutableSetOf(), bindings::get)
    for (button in active) if (button !in next) send(button, false)
    for (button in next) if (button !in active) send(button, true)
    active.clear()
    active.addAll(next)
  }

  companion object {
    private val DPAD = setOf(Button.DPAD_UP, Button.DPAD_DOWN, Button.DPAD_LEFT, Button.DPAD_RIGHT)
  }
}
