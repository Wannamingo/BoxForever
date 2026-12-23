package com.rfandango.haku_x.online

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.random.Random

/** Owns membership for the launcher and signaling for each bound native run. */
internal class RoomControlService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val client by lazy { RoomClient(this) }
  private val membership by lazy { RoomMembership(client, SystemClock::elapsedRealtime) }
  private val voice by lazy { RoomVoice(applicationContext, scope, membership, client) }
  private val voiceBridges = mutableMapOf<String, RoomVoiceBridge>()
  private val jobs = mutableMapOf<String, Job>()

  inner class LibraryBinding : Binder() {
    val rooms get() = membership
    val roomVoice get() = voice
  }

  override fun onCreate() {
    super.onCreate()
    scope.launch {
      var backoff = 1_000L
      while (isActive) {
        val state = membership.state.value.connection
        val next = if (state == RoomConnection.IDLE || state == RoomConnection.ENDED) state
          else membership.refresh().connection
        if (next == RoomConnection.RECOVERING) {
          delay(backoff + Random.nextLong(0, backoff / 4))
          backoff = (backoff * 2).coerceAtMost(12_000)
        } else {
          backoff = 1_000L
          delay(3_000)
        }
      }
    }
  }

  override fun onBind(intent: Intent): IBinder {
    if (intent.action == LIBRARY) return LibraryBinding()
    val run = RoomRun.open(this, intent.data?.lastPathSegment) ?: return Binder()
    jobs[run.id]?.cancel()
    if (!run.xboxLive) jobs[run.id] = scope.launch { signal(run) }
    return RoomVoiceBridge(scope, voice, membership, run.roomId)
      .also { voiceBridges.put(run.id, it)?.close() }.binder
  }

  override fun onUnbind(intent: Intent): Boolean {
    intent.data?.lastPathSegment?.let {
      jobs.remove(it)?.cancel()
      voiceBridges.remove(it)?.close()
    }
    return false
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private data class SignalingLink(val link: RoomRunLink, var posted: Boolean = false, var received: Boolean = false)

  private suspend fun signal(run: RoomRun) {
    var generation = run.generation
    val roomId = run.roomId
    val participants = run.participants
    val links = run.links
    val signaling = links.map(::SignalingLink)
    var retry = false
    var retrySince = 0L
    var lease = 0L
    var wait = 500L
    try {
      Log.i(TAG, "Signaling active")
      while (currentCoroutineContext().isActive) {
        try {
          val state = membership.state.value
          if (state.connection == RoomConnection.CHECKING || state.connection == RoomConnection.RECOVERING) {
            // The native channel enforces the last confirmed monotonic deadline by itself.
            delay(500)
            continue
          }
          val room = state.room
          if (room?.id != roomId || room.members.size < 2 ||
            participants.isNotEmpty() && room.members.map { it.id }.toSet() != participants) {
            throw RoomFailure("membership_inactive")
          }
          if (state.leaseDeadline != lease) {
            run.lease(state.leaseDeadline)
            lease = state.leaseDeadline
          }
          val now = SystemClock.elapsedRealtime()
          if (File(run.directory, "retry.request").exists()) {
            if (retrySince == 0L) retrySince = now
          } else retrySince = 0L
          if (room.generation < generation) {
            // The prepare response can be ahead of the next room status poll.
            delay(250)
            continue
          }
          if (room.generation > generation) {
            if (retry) throw RoomFailure("retry_limit")
            run.configure(client.prepare(room, run.build, run.id), expectedLinks = links)
            retry = true
            generation = room.generation
            signaling.forEach { link -> link.posted = false; link.received = false }
            run.write("retry.approved", "1")
            Log.i(TAG, "Signaling resumed with a new generation")
          } else if (!retry && retrySince > 0 && now - retrySince > 12_000) {
            client.restart(roomId, generation)
            membership.refresh()
            continue
          }
          for (slot in signaling) {
            val link = slot.link
            val local = File(link.directory, if (retry) "local.retry.sdp" else "local.sdp")
            if (!slot.posted && local.length() in 1..32767) {
              client.send(roomId, generation, local.readText(Charsets.US_ASCII), link.peer)
              slot.posted = true
            }
            if (!slot.received) client.receive(roomId, generation, link.peer)?.let {
              run.write(link.directory, if (retry) "remote.retry.sdp" else "remote.sdp", it)
              slot.received = true
            }
          }
          wait = if (signaling.all { it.posted && it.received }) 2_500 else 500
        } catch (e: CancellationException) {
          throw e
        } catch (e: RoomFailure) {
          if (e.code in setOf("membership_inactive", "session_expired", "waiting_for_peer", "retry_limit",
              "description_already_set", "transport_replaced", "invalid_sdp", "invalid_transport",
              "peer_unavailable", "peer_required", "peer_not_required")) {
            Log.i(TAG, "Signaling ended (${e.code})")
            return
          }
          if (e.code == "stale_generation") membership.refresh()
          wait = (wait * 2).coerceIn(500, 5_000)
        } catch (_: Exception) {
          wait = (wait * 2).coerceIn(500, 5_000)
        }
        delay(wait)
      }
    } finally {
      runCatching { run.revoke() }
      for (name in listOf("ice-server", "stun-server")) {
        File(run.directory, name).delete()
      }
      links.forEach { link ->
        for (name in listOf("local.sdp", "remote.sdp", "local.retry.sdp", "remote.retry.sdp")) {
          File(link.directory, name).delete()
        }
      }
    }
  }

  companion object {
    const val LIBRARY = "com.rfandango.haku_x.online.LIBRARY"
    private const val TAG = "BoxForever-Online"
  }
}
