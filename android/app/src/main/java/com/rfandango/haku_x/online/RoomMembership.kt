package com.rfandango.haku_x.online

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class RoomConnection { CHECKING, IDLE, READY, RECOVERING, ENDED }

internal data class RoomStatus(
  val connection: RoomConnection = RoomConnection.CHECKING,
  val room: PrivateRoom? = null,
  val leaseDeadline: Long = 0,
)

/** The app-process service is the single owner of the room lease. */
internal class RoomMembership(private val directory: Directory, private val now: () -> Long) {
  interface Directory {
    var rememberedRoomId: String?
    fun current(): PrivateRoom?
    fun heartbeat(id: String): PrivateRoom
  }

  private val lock = Mutex()
  private val status = MutableStateFlow(RoomStatus())
  val state = status.asStateFlow()
  private var renewAt = 0L

  suspend fun refresh(renew: Boolean = false): RoomStatus = withContext(Dispatchers.IO) {
    lock.withLock {
      val before = status.value
      val started = now()
      val previousRoom = before.room
      if (before.connection == RoomConnection.ENDED) return@withLock before
      if (previousRoom != null && started >= before.leaseDeadline) return@withLock ended()

      try {
        val renewing = previousRoom?.takeIf { renew || started >= renewAt }
        val room = if (renewing != null) directory.heartbeat(renewing.id) else directory.current()
        when {
          previousRoom != null && room?.id != previousRoom.id -> ended()
          room == null -> if (directory.rememberedRoomId != null) ended() else publish(RoomStatus(RoomConnection.IDLE))
          else -> {
            if (renewing != null) renewAt = started + HEARTBEAT_INTERVAL
            accept(room, started)
          }
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (e is RoomFailure && e.code in setOf("membership_inactive", "session_expired") ||
          previousRoom != null && now() >= before.leaseDeadline) {
          ended()
        } else {
          publish(before.copy(connection = RoomConnection.RECOVERING))
        }
      }
    }
  }

  // Serialize explicit create, join, rotate and leave with requests that update the lease.
  suspend fun change(request: () -> PrivateRoom?): PrivateRoom? = withContext(Dispatchers.IO) {
    lock.withLock {
      val started = now()
      val room = request()
      if (room == null) {
        directory.rememberedRoomId = null
        publish(RoomStatus(RoomConnection.IDLE))
      } else {
        renewAt = started
        accept(room, started)
      }
      room
    }
  }

  suspend fun requireRoom(id: String, renew: Boolean = false): RoomStatus {
    val status = refresh(renew)
    if (status.connection == RoomConnection.RECOVERING) throw RoomFailure("unavailable")
    if (status.room?.id != id) throw RoomFailure("membership_inactive")
    return status
  }

  private fun accept(room: PrivateRoom, started: Long): RoomStatus {
    val deadline = started + room.leaseSeconds * 1_000
    if (deadline <= now()) return ended()
    directory.rememberedRoomId = room.id
    return publish(RoomStatus(RoomConnection.READY, room, deadline))
  }

  private fun ended() = publish(RoomStatus(RoomConnection.ENDED))

  private fun publish(value: RoomStatus): RoomStatus {
    status.value = value
    return value
  }

  private companion object {
    const val HEARTBEAT_INTERVAL = 25_000L
  }
}
