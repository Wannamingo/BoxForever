package com.rfandango.haku_x.input

/** After release, wait for neutral so a panning stick can't move the game immediately. */
internal class LoupeStickCapture {
  private var owner: Int? = null
  private val awaitingNeutral = mutableSetOf<Int>()

  fun owns(deviceId: Int) = owner == deviceId

  fun capture(deviceId: Int): Boolean {
    if (owner != null) return false
    owner = deviceId
    awaitingNeutral.remove(deviceId)
    return true
  }

  fun release(deviceId: Int) {
    if (!owns(deviceId)) return
    owner = null
    awaitingNeutral += deviceId
  }

  fun blocks(deviceId: Int, x: Int, y: Int): Boolean {
    if (owns(deviceId)) return true
    if (x == 0 && y == 0) awaitingNeutral.remove(deviceId)
    return deviceId in awaitingNeutral
  }

  fun retain(assigned: Set<Int>) {
    if (owner !in assigned) owner = null
    awaitingNeutral.retainAll(assigned)
  }
}
