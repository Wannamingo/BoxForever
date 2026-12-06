package com.rfandango.haku_x.ui

internal enum class PauseActionId {
  EXIT, RESUME, FAST_FORWARD, SAVE, LOAD, REWIND, SETTINGS,
  ASPECT, VOLUME, HUD, QUICK_SETTINGS, TOUCH_PROFILE, RACING_STEERING, RACING_GYRO,
  SAVE_REPLAY, RESTART, EDIT_CONTROLS, TOGGLE_CONTROLS, PLAYERS, RECENTER,
  PICTURE, SHADERS, CALIBRATION, CHEATS, SCREENSHOT, TOGGLE_REPLAY, MOVIE_ASPECT, REPORT, REORDER,
}

internal object PauseOrder {
  fun read(value: String): List<PauseActionId> {
    val ids = PauseActionId.entries.associateBy { it.name }
    return value.split(',').mapNotNull(ids::get).distinct()
  }

  fun write(order: List<PauseActionId>): String = order.joinToString(",") { it.name }

  fun arrange(visible: List<PauseActionId>, saved: List<PauseActionId>): List<PauseActionId> {
    if (saved.isEmpty()) return visible
    return complete(saved).filter { it in visible }
  }

  // Keep the positions of actions that are unavailable in the current game.
  fun remember(visible: List<PauseActionId>, previous: List<PauseActionId>): List<PauseActionId> {
    val replacement = visible.iterator()
    return complete(previous).map { if (it in visible) replacement.next() else it }
  }

  private fun complete(order: List<PauseActionId>) = order + PauseActionId.entries.filterNot { it in order }
}
