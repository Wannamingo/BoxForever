package com.rfandango.haku_x.online

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.Locale

internal enum class RoomHealth {
  CONNECTING, READY, UNSTABLE, RECOVERING, FAILED, ENDED, GAME_SESSION_ENDED, IDENTITY_CONFLICT,
  WAITING_FOR_PLAYER, BEFORE_GAME, ROOM_SERVICE_UNAVAILABLE, ROOM_ACTION_FAILED, METRICS_UNAVAILABLE,
  INVITATION_UNAVAILABLE, GAME_INCOMPATIBLE, ROOM_UNAVAILABLE, RATE_LIMITED,
}

internal enum class GameRoute { DIRECT, RELAY }

internal data class GamePathMetrics(
  val replies: Int, val lost: Int, val medianMs: Int?, val p95Ms: Int?, val jitterMs: Int?,
  val framesSent: Long, val framesReceived: Long,
) {
  val measured get() = replies + lost
  val unstable get() = (measured >= 5 && lost * 10 >= measured) ||
    (replies >= 5 && ((p95Ms ?: 0) >= 250 || (jitterMs ?: 0) >= 35))
}

internal data class RoomDiagnostics(
  val health: RoomHealth,
  val route: GameRoute? = null,
  val path: GamePathMetrics? = null,
) {
  /** Construct the entire export from fixed labels, enums and measured numbers. */
  fun report(): String = buildString {
    appendLine("BoxForever System Link diagnostics v1")
    appendLine("state=${health.name.lowercase(Locale.ROOT)}")
    appendLine("route=${route?.name?.lowercase(Locale.ROOT) ?: "unavailable"}")
    path?.let {
      appendLine("frames_sent=${it.framesSent}")
      appendLine("frames_received=${it.framesReceived}")
      if (route != null) {
        appendLine("game_path_probes_replied=${it.replies}")
        appendLine("game_path_probes_timed_out=${it.lost}")
        it.medianMs?.let { value -> appendLine("game_path_rtt_p50_ms=$value") }
        it.p95Ms?.let { value -> appendLine("game_path_rtt_p95_ms=$value") }
        it.jitterMs?.let { value -> appendLine("game_path_rtt_variation_ewma_ms=$value") }
      }
    }
  }

  companion object {
    private const val RECORD_LIMIT = 192
    private const val MAX_AGE_MS = 8_000L
    private const val MAX_PROBES = 24
    private const val MAX_SAMPLE_MS = 60_000L
    private val integer = Regex("-?[0-9]{1,19}")

    fun lobby(connection: RoomConnection, players: Int, failure: String?): RoomDiagnostics = RoomDiagnostics(
      when {
        connection == RoomConnection.ENDED -> RoomHealth.ENDED
        connection == RoomConnection.RECOVERING -> RoomHealth.ROOM_SERVICE_UNAVAILABLE
        failure != null -> when (failure) {
          "unavailable", "online_disabled" -> RoomHealth.ROOM_SERVICE_UNAVAILABLE
          "invalid_invite", "invite_not_found", "invite_expired", "invite_revoked" -> RoomHealth.INVITATION_UNAVAILABLE
          "missing_game", "local_disc_required", "incompatible_edition", "incompatible_title_update",
          "incompatible_mods", "unsupported_profile" -> RoomHealth.GAME_INCOMPATIBLE
          "room_full", "public_room_unavailable", "admission_denied", "membership_inactive",
          "waiting_for_peer", "stale_generation" -> RoomHealth.ROOM_UNAVAILABLE
          "rate_limited" -> RoomHealth.RATE_LIMITED
          else -> RoomHealth.ROOM_ACTION_FAILED
        }
        connection == RoomConnection.CHECKING -> RoomHealth.CONNECTING
        players == 1 -> RoomHealth.WAITING_FOR_PLAYER
        else -> RoomHealth.BEFORE_GAME
      },
    )

    fun read(directory: File, launchAt: Long, elapsedNow: () -> Long): RoomDiagnostics {
      val record = try {
        File(directory, "diagnostics").inputStream().use { stream ->
          // The native producer replaces this file atomically. Read at most one bounded record.
          val size = stream.channel.size()
          if (size !in 1..RECORD_LIMIT.toLong()) null else {
            val bytes = ByteArray(size.toInt())
            DataInputStream(stream).readFully(bytes)
            bytes.toString(Charsets.US_ASCII)
          }
        }
      } catch (_: IOException) {
        null
      }
      val now = elapsedNow()
      return record?.let { parse(it, now) }
        ?: RoomDiagnostics(if (now - launchAt < 30_000) RoomHealth.CONNECTING else RoomHealth.METRICS_UNAVAILABLE)
    }

    fun parse(record: String, now: Long): RoomDiagnostics? {
      if (record.length > RECORD_LIMIT || !record.endsWith('\n')) return null
      val fields = record.dropLast(1).split(' ')
      if (fields.size != 11 || fields.any { !integer.matches(it) }) return null
      val values = fields.map { it.toLongOrNull() ?: return null }
      if (values[0] != 1L || values[1] !in 1..now || now - values[1] > MAX_AGE_MS) return null
      val state = when (values[2]) {
        0L -> RoomHealth.CONNECTING
        1L -> RoomHealth.READY
        2L -> RoomHealth.RECOVERING
        3L -> RoomHealth.FAILED
        4L -> RoomHealth.GAME_SESSION_ENDED
        5L -> RoomHealth.IDENTITY_CONFLICT
        else -> return null
      }
      val route = when (values[3]) {
        0L -> null
        1L -> GameRoute.DIRECT
        2L -> GameRoute.RELAY
        else -> return null
      }
      if ((route != null) != (state == RoomHealth.READY || state == RoomHealth.IDENTITY_CONFLICT)) return null
      val (replies, lost, median, p95, jitter) = values.subList(4, 9)
      if (replies !in 0..MAX_PROBES.toLong() || lost !in 0..MAX_PROBES.toLong() ||
        replies + lost > MAX_PROBES || route == null && replies + lost != 0L ||
        (replies == 0L && (median != -1L || p95 != -1L)) ||
        (replies > 0L && (median !in 0..MAX_SAMPLE_MS || p95 !in median..MAX_SAMPLE_MS)) ||
        (replies < 2L && jitter != -1L) || (replies >= 2L && jitter !in 0..MAX_SAMPLE_MS) ||
        values[9] < 0 || values[10] < 0) return null
      val metrics = GamePathMetrics(
        replies.toInt(), lost.toInt(), median.takeIf { it >= 0 }?.toInt(),
        p95.takeIf { it >= 0 }?.toInt(), jitter.takeIf { it >= 0 }?.toInt(), values[9], values[10],
      )
      return RoomDiagnostics(if (state == RoomHealth.READY && metrics.unstable) RoomHealth.UNSTABLE else state, route, metrics)
    }
  }
}
