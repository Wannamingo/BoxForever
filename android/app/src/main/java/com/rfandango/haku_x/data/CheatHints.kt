package com.rfandango.haku_x.data

import android.content.Context
import com.rfandango.haku_x.R

internal object CheatHints {
  private val circuit = listOf(XInput.DPAD_DOWN, XInput.RT, XInput.RT, XInput.RT,
    XInput.BLACK, XInput.BLACK, XInput.BLACK, XInput.X)

  fun forGame(context: Context, key: String): List<Pair<String, String>> {
    if (!key.matches(Regex("[0-9a-fA-F]{8}\\.[0-9]+"))) return emptyList()
    return when (key.substringBefore('.').uppercase()) {
      "45410047" -> {
        val config = Controllers.load(context)
        val devices = Controllers.connected()
        val players = config.assign(devices)
        val profile = devices.firstOrNull { players[it.id] == 0 }?.let(config::profileFor)
        val sequence = circuit.joinToString(" · ") { input ->
          val xbox = when (input) {
            XInput.DPAD_DOWN -> "↓"
            XInput.RT -> "RT"
            XInput.BLACK -> context.getString(R.string.cheat_xbox_black)
            else -> "X"
          }
          val mapped = profile?.bind?.get(input).orEmpty().joinToString(" / ", transform = Controllers::label)
          if (mapped.isEmpty() || mapped.equals(xbox, ignoreCase = true)) xbox else "$xbox ($mapped)"
        }
        listOf(context.getString(R.string.cheat_unlock_circuit) to
          context.getString(R.string.cheat_circuit_instructions, sequence))
      }
      "4156003C" -> listOf(context.getString(R.string.cheat_rail_balance) to
        context.getString(R.string.cheat_rail_instructions, "straightedge"))
      else -> emptyList()
    }
  }
}
