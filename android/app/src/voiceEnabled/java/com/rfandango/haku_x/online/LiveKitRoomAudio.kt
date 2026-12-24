package com.rfandango.haku_x.online

import android.content.Context
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.NoAudioHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal fun createRoomAudio(context: Context, scope: CoroutineScope): RoomAudio = LiveKitRoomAudio(context, scope)

private class LiveKitRoomAudio(context: Context, scope: CoroutineScope) : RoomAudio {
  private val room = LiveKit.create(context.applicationContext, overrides = LiveKitOverrides(
    audioOptions = AudioOptions(audioOutputType = AudioType.MediaAudioType(), audioHandler = NoAudioHandler(),
      disableAudioPrewarming = true),
  ))
  private val connection = MutableStateFlow(VoiceLink.CONNECTING)
  override val link = connection.asStateFlow()
  private val activeSpeakers = MutableStateFlow<List<String>>(emptyList())
  override val speakers = activeSpeakers.asStateFlow()

  private val events = scope.launch(start = CoroutineStart.UNDISPATCHED) {
    room.events.collect { event ->
      when (event) {
        is RoomEvent.Connected, is RoomEvent.Reconnected -> connection.value = VoiceLink.READY
        is RoomEvent.ActiveSpeakersChanged -> {
          activeSpeakers.value = event.speakers.filter { it != room.localParticipant }
            .map { it.name.orEmpty().take(32) }.distinct().take(4)
        }
        is RoomEvent.Reconnecting -> {
          activeSpeakers.value = emptyList()
          connection.value = VoiceLink.RECOVERING
        }
        is RoomEvent.Disconnected, is RoomEvent.FailedToConnect -> {
          activeSpeakers.value = emptyList()
          connection.value = VoiceLink.DISCONNECTED
        }
        else -> Unit
      }
    }
  }

  override suspend fun connect(ticket: RoomVoiceTicket) {
    room.connect(ticket.url, ticket.token, ConnectOptions(autoSubscribe = true, audio = false, video = false))
  }

  override suspend fun microphone(enabled: Boolean): Boolean =
    room.localParticipant.setMicrophoneEnabled(enabled)

  override fun muteInput(muted: Boolean) = room.setMicrophoneMute(muted)

  override fun close() {
    events.cancel()
    room.release()
  }
}
