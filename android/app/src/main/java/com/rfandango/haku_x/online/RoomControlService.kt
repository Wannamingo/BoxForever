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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Owns HTTP signaling in the app process, for as long as NativeCoreActivity is bound. */
internal class RoomControlService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val binding = Binder()
  private var jobs = mutableMapOf<String, Job>()

  override fun onBind(intent: Intent): IBinder {
    val run = RoomRun.open(this, intent.data?.lastPathSegment) ?: return binding
    jobs[run.id]?.cancel()
    jobs[run.id] = scope.launch { signal(run) }
    return binding
  }

  override fun onUnbind(intent: Intent): Boolean {
    intent.data?.lastPathSegment?.let { jobs.remove(it)?.cancel() }
    return false
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private suspend fun signal(run: RoomRun) {
    val client = RoomClient(this)
    var generation = run.generation
    val roomId = run.roomId
    var retry = false
    var posted = false
    var received = false
    var nextCheck = 0L
    var nextHeartbeat = 0L
    var retrySince = 0L
    var wait = 500L
    try {
      Log.i(TAG, "Signaling active")
      while (scope.isActive) {
        try {
          val now = SystemClock.elapsedRealtime()
          if (now >= nextCheck) {
            val room = if (now >= nextHeartbeat) {
              client.heartbeat(roomId).also { run.lease(it); nextHeartbeat = now + 25_000 }
            } else client.current()
            if (room?.id != roomId || room.names.size != 2) throw RoomFailure("membership_inactive")
            nextCheck = now + 3_000
            if (File(run.directory, "retry.request").exists()) {
              if (retrySince == 0L) retrySince = now
            } else retrySince = 0L
            if (room.generation != generation) {
              if (retry) throw RoomFailure("retry_limit")
              val transport = client.prepare(room, run.build)
              run.configure(transport)
              retry = true
              generation = room.generation
              posted = false
              received = false
              run.write("retry.approved", "1")
              Log.i(TAG, "Signaling resumed with a new generation")
            } else if (!retry && retrySince > 0 && now - retrySince > 12_000) {
              client.restart(roomId, generation)
              nextCheck = 0L
              continue
            }
          }
          val local = File(run.directory, if (retry) "local.retry.sdp" else "local.sdp")
          if (!posted && local.length() in 1..32767) {
            client.send(roomId, generation, local.readText(Charsets.US_ASCII))
            posted = true
          }
          if (!received) client.receive(roomId, generation)?.let {
            run.write(if (retry) "remote.retry.sdp" else "remote.sdp", it)
            received = true
          }
          wait = if (posted && received) 2_500 else 500
        } catch (e: CancellationException) {
          throw e
        } catch (e: RoomFailure) {
          if (e.code in setOf("membership_inactive", "session_expired", "waiting_for_peer", "retry_limit",
              "description_already_set", "invalid_sdp", "invalid_transport")) {
            Log.i(TAG, "Signaling ended (${e.code})")
            return
          }
          if (e.code == "stale_generation") nextCheck = 0L
          wait = (wait * 2).coerceIn(500, 5_000)
        } catch (_: Exception) {
          wait = (wait * 2).coerceIn(500, 5_000)
        }
        delay(wait)
      }
    } finally {
      runCatching { run.revoke() }
      // The room and its lease survive exit from the game. Only this run's ICE material is removed.
      for (name in listOf("ice-server", "stun-server", "local.sdp", "remote.sdp", "local.retry.sdp", "remote.retry.sdp")) {
        File(run.directory, name).delete()
      }
    }
  }

  companion object {
    private const val TAG = "BoxForever-Online"
  }
}
