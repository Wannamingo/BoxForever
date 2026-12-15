package com.rfandango.haku_x.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RoomDiagnosticsTest {
  @Test fun gameProbeStatusAndReportUseOnlyTheMeasuredRouteAndCounters() {
    val snapshot = checkNotNull(RoomDiagnostics.parse("1 9500 1 1 11 1 57 112 8 193 201\n", 10_000))
    assertEquals(RoomHealth.READY, snapshot.health)
    assertEquals(GameRoute.DIRECT, snapshot.route)
    assertEquals(
      """
      BoxForever System Link diagnostics v1
      state=ready
      route=direct
      frames_sent=193
      frames_received=201
      game_path_probes_replied=11
      game_path_probes_timed_out=1
      game_path_rtt_p50_ms=57
      game_path_rtt_p95_ms=112
      game_path_rtt_variation_ewma_ms=8

      """.trimIndent(),
      snapshot.report(),
    )
    val degraded = checkNotNull(RoomDiagnostics.parse("1 9500 1 2 7 2 103 170 9 44 31\n", 10_000))
    assertEquals(GameRoute.RELAY, degraded.route)
    assertEquals(RoomHealth.UNSTABLE, degraded.health)
    val highVariation = checkNotNull(RoomDiagnostics.parse("1 9500 1 2 7 0 103 170 35 44 31\n", 10_000))
    assertEquals(RoomHealth.UNSTABLE, highVariation.health)
  }

  @Test fun waitingAndRecoveryDoNotInventLatencyOrLoss() {
    val lobby = RoomDiagnostics.lobby(RoomConnection.READY, 1, null)
    assertEquals(RoomHealth.WAITING_FOR_PLAYER, lobby.health)
    assertFalse(lobby.report().contains("game_path"))
    val recovering = checkNotNull(RoomDiagnostics.parse("1 9500 2 0 0 0 -1 -1 -1 50 42\n", 10_000))
    assertEquals(RoomHealth.RECOVERING, recovering.health)
    assertNull(recovering.route)
    assertFalse(recovering.report().contains("game_path"))
    val ended = checkNotNull(RoomDiagnostics.parse("1 9500 4 0 0 0 -1 -1 -1 50 42\n", 10_000))
    assertEquals(RoomHealth.GAME_SESSION_ENDED, ended.health)
    assertFalse(ended.report().contains("rtt"))
    val pending = checkNotNull(RoomDiagnostics.parse("1 9500 1 1 0 0 -1 -1 -1 0 0\n", 10_000))
    assertEquals(RoomHealth.READY, pending.health)
    assertFalse(pending.report().contains("rtt"))
  }

  @Test fun staleInvalidOrSecretBearingRecordsAreRejected() {
    val now = 15_000L
    for (record in listOf(
      "1 5000 1 1 11 1 57 112 8 193 201\n",
      "1 15001 1 1 11 1 57 112 8 193 201\n",
      "1 14999 1 4 11 1 57 112 8 193 201\n",
      "1 14999 2 1 11 1 57 112 8 193 201\n",
      "1 14999 1 1 23 2 57 112 8 193 201\n",
      "1 14999 1 1 11 1 57 112 8 -1 201\n",
      "1 14999 1 1 11 1 57 112 8 193 201\nsecret=do-not-export\n",
      "1 14999 1 1 11 1 192.0.2.18 112 8 193 201\n",
    )) {
      assertNull(RoomDiagnostics.parse(record, now))
    }
    val secret = "turn:user:password@example.invalid:3478"
    val failure = RoomDiagnostics.lobby(RoomConnection.READY, 0, secret)
    assertEquals(RoomHealth.ROOM_ACTION_FAILED, failure.health)
    assertFalse(failure.report().contains(secret))
  }
}
