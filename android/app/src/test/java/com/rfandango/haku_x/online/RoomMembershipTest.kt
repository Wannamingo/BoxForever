package com.rfandango.haku_x.online

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class RoomMembershipTest {
  @Test fun restoredRoomKeepsItsMembershipAndRenewsOnSchedule() = runBlocking {
    val server = Directory()
    server.rememberedRoomId = ROOM.id
    val membership = RoomMembership(server) { server.now }

    assertEquals(ROOM, membership.refresh().room)
    assertEquals(0, server.heartbeats)
    membership.refresh()
    assertEquals(1, server.heartbeats)
    server.now += 24_999L
    membership.refresh()
    assertEquals(1, server.heartbeats)
    server.now += 1
    membership.refresh()
    assertEquals(2, server.heartbeats)
    assertEquals(ROOM.id, server.rememberedRoomId)
  }

  @Test fun outageKeepsConfirmedLeaseAndRecoveryReusesSameRoom() = runBlocking {
    val server = Directory()
    val membership = RoomMembership(server) { server.now }
    val initial = membership.refresh()
    server.now += 2_000
    server.failure = IOException("offline")
    val recovering = membership.refresh()

    assertEquals(RoomConnection.RECOVERING, recovering.connection)
    assertEquals(initial.leaseDeadline, recovering.leaseDeadline)
    assertEquals(ROOM, recovering.room)
    server.failure = null
    val recovered = membership.refresh()
    assertEquals(RoomConnection.READY, recovered.connection)
    assertEquals(ROOM, recovered.room)
  }

  @Test fun timeoutAndSessionRevocationEndAccessWithoutJoiningAgain() = runBlocking {
    val server = Directory()
    val membership = RoomMembership(server) { server.now }
    val initial = membership.refresh()
    server.now = initial.leaseDeadline
    val calls = server.requests
    assertEquals(RoomConnection.ENDED, membership.refresh(renew = true).connection)
    assertEquals(RoomConnection.ENDED, membership.refresh().connection)
    assertEquals(calls, server.requests)

    val restored = RoomMembership(server) { server.now }
    server.failure = RoomFailure("session_expired")
    assertEquals(RoomConnection.ENDED, restored.refresh().connection)
    assertNull(restored.state.value.room)
    assertEquals(ROOM.id, server.rememberedRoomId)
  }

  @Test fun slowResponseDoesNotExtendLeaseByTimeSpentInRequest() = runBlocking {
    val server = Directory()
    server.responseDelay = 4_000
    val membership = RoomMembership(server) { server.now }
    val started = server.now
    val status = membership.refresh()
    assertEquals(started + ROOM.leaseSeconds * 1_000, status.leaseDeadline)
  }

  @Test fun explicitLeaveClearsRememberedRoomAndColdStartCanExplainExpiry() = runBlocking {
    val server = Directory()
    val membership = RoomMembership(server) { server.now }
    membership.change { ROOM }
    membership.change { server.room = null; null }
    assertEquals(RoomConnection.IDLE, membership.state.value.connection)
    assertNull(server.rememberedRoomId)

    server.rememberedRoomId = ROOM.id
    val restored = RoomMembership(server) { server.now }
    assertEquals(RoomConnection.ENDED, restored.refresh().connection)
  }

  private class Directory : RoomMembership.Directory {
    override var rememberedRoomId: String? = null
    var room: OnlineRoom? = ROOM
    var failure: Exception? = null
    var now = 1_000L
    var requests = 0
    var heartbeats = 0
    var responseDelay = 0L

    override fun current(): OnlineRoom? {
      requests++
      now += responseDelay
      failure?.let { throw it }
      return room
    }

    override fun heartbeat(id: String): OnlineRoom {
      assertEquals(ROOM.id, id)
      heartbeats++
      return current() ?: throw RoomFailure("membership_inactive")
    }
  }

  private companion object {
    val ROOM = OnlineRoom("one", "host", listOf(RoomPlayer("host", "Host"), RoomPlayer("guest", "Guest")), 2, 60, null)
  }
}
