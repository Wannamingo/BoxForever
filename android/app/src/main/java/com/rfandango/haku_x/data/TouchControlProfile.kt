package com.rfandango.haku_x.data

enum class TouchControlProfile(val id: String) {
  CLASSIC("classic"), SHOOTER("shooter"), RACING("racing");

  companion object {
    fun supportsShooter(gameKey: String) = gameKey.substringBefore('.').equals("4D530064", ignoreCase = true)
    fun usesBurnoutRacingLabels(gameKey: String) = gameKey.substringBefore('.').equals("4541005B", ignoreCase = true)

    fun availableForGame(gameKey: String): List<TouchControlProfile> = when {
      supportsShooter(gameKey) -> listOf(CLASSIC, SHOOTER, RACING)
      gameKey.isNotBlank() -> listOf(CLASSIC, RACING)
      else -> listOf(CLASSIC)
    }

    fun selection(gameKey: String, id: String?) = availableForGame(gameKey).firstOrNull { it.id == id }

    fun forGame(gameKey: String, id: String?) = selection(gameKey, id) ?: CLASSIC
  }
}

enum class RacingSteering(val id: String) {
  WHEEL("wheel"), ARROWS("arrows");

  companion object {
    fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: WHEEL
  }
}
