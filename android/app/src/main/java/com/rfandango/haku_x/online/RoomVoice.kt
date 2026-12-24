package com.rfandango.haku_x.online

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.rfandango.haku_x.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

internal data class RoomVoiceTicket(val url: String, val token: String)

internal enum class VoiceLink { OFF, CONNECTING, READY, RECOVERING, DISCONNECTED }

internal data class RoomVoiceState(
  val available: Boolean = false,
  val link: VoiceLink = VoiceLink.OFF,
  val talking: Boolean = false,
  val requested: Boolean = false,
  val speakers: List<String> = emptyList(),
)

internal interface RoomAudio {
  val link: StateFlow<VoiceLink>
  val speakers: StateFlow<List<String>>
  suspend fun connect(ticket: RoomVoiceTicket)
  suspend fun microphone(enabled: Boolean): Boolean
  fun muteInput(muted: Boolean)
  fun close()
}

internal interface RoomVoiceCommands {
  fun listen(enabled: Boolean)
  fun talk(enabled: Boolean)
}

/** Audio belongs to room membership, independently of native Ethernet signaling. */
internal class RoomVoice(
  private val context: Context,
  scope: CoroutineScope,
  membership: RoomMembership,
  private val client: RoomClient,
) : RoomVoiceCommands {
  private val stateFlow = MutableStateFlow(RoomVoiceState())
  val state = stateFlow.asStateFlow()
  private val disabledFor = MutableStateFlow<String?>(null)
  private val requested = MutableStateFlow(false)
  private var roomId: String? = null
  private var audio: RoomAudio? = null

  fun isForRoom(id: String): Boolean = roomId == id

  init {
    if (BuildConfig.ONLINE_VOICE) {
      scope.launch(Dispatchers.Main.immediate) {
        combine(membership.state, disabledFor) { status, disabled ->
          val id = status.room?.takeIf { it.voiceAvailable }?.id
          id to (id != null && id != disabled)
        }.distinctUntilChanged().collectLatest { (id, listen) ->
          talk(false)
          roomId = id
          stateFlow.value = RoomVoiceState(id != null, if (listen) VoiceLink.CONNECTING else VoiceLink.OFF)
          if (listen && id != null) listenTo(id)
        }
      }
    }
  }

  override fun listen(enabled: Boolean) {
    if (!enabled) talk(false)
    disabledFor.value = if (enabled) null else roomId
  }

  override fun talk(enabled: Boolean) {
    val permitted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    requested.value = enabled && permitted && stateFlow.value.link == VoiceLink.READY
    stateFlow.update { it.copy(requested = requested.value) }
    if (!requested.value) {
      audio?.muteInput(true)
      stateFlow.update { it.copy(talking = false) }
    }
  }

  private suspend fun listenTo(id: String) = coroutineScope {
    var backoff = 1_000L
    while (isActive) {
      try {
        val ticket = withContext(Dispatchers.IO) { client.voiceToken(id) }
        connect(ticket) { backoff = 1_000L }
      } catch (e: CancellationException) {
        throw e
      } catch (e: RoomFailure) {
        if (e.code == "voice_disabled" || e.code == "membership_inactive" || e.code == "session_expired") {
          stateFlow.value = RoomVoiceState()
          return@coroutineScope
        }
      } catch (_: Exception) {
        // Media failure never changes the game channel or room membership.
      }
      stateFlow.value = RoomVoiceState(true, VoiceLink.RECOVERING)
      delay(backoff + Random.nextLong(0, backoff / 4))
      backoff = (backoff * 2).coerceAtMost(12_000)
    }
  }

  private suspend fun connect(ticket: RoomVoiceTicket, onReady: () -> Unit) = coroutineScope {
    val connection = createRoomAudio(context, this)
    audio = connection
    connection.muteInput(true)
    val observer = launch {
      connection.link.collect { link ->
        if (link == VoiceLink.READY) onReady() else talk(false)
        stateFlow.update { it.copy(link = if (link == VoiceLink.DISCONNECTED) VoiceLink.RECOVERING else link,
          speakers = if (link == VoiceLink.READY) connection.speakers.value else emptyList()) }
      }
    }
    val speakerObserver = launch {
      connection.speakers.collect { speakers ->
        stateFlow.update { it.copy(speakers = if (it.link == VoiceLink.READY) speakers else emptyList()) }
      }
    }
    val microphone = launch {
      combine(requested, connection.link) { enabled, link -> enabled && link == VoiceLink.READY }
        .distinctUntilChanged().collect { enabled ->
          val sent = try {
            connection.microphone(enabled)
          } catch (e: CancellationException) {
            throw e
          } catch (_: Exception) {
            false
          }
          val talking = sent && enabled && requested.value && connection.link.value == VoiceLink.READY
          connection.muteInput(!talking)
          if (enabled && !talking) talk(false)
          stateFlow.update { it.copy(talking = talking) }
        }
    }
    try {
      val initial = withTimeoutOrNull(15_000) {
        connection.connect(ticket)
        connection.link.first { it == VoiceLink.READY || it == VoiceLink.DISCONNECTED }
      }
      if (initial == VoiceLink.READY) connection.link.first { it == VoiceLink.DISCONNECTED }
    } finally {
      observer.cancel()
      speakerObserver.cancel()
      microphone.cancel()
      talk(false)
      audio = null
      connection.close()
    }
  }
}
