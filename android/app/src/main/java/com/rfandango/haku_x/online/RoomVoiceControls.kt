package com.rfandango.haku_x.online

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfandango.haku_x.R

@Composable
internal fun RoomVoiceControls(voice: RoomVoice) {
  val state by voice.state.collectAsStateWithLifecycle()
  if (!state.available) return
  val context = LocalContext.current
  var grantedForToggle by remember { mutableStateOf(false) }
  var denied by remember { mutableStateOf(false) }
  var held by remember { mutableStateOf(false) }
  var controllerOwner by remember { mutableStateOf<Int?>(null) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
    denied = !allowed
    if (allowed && grantedForToggle) voice.talk(true)
    grantedForToggle = false
  }
  fun startTalking(hold: Boolean) {
    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      denied = false
      held = hold
      voice.talk(true)
    } else {
      grantedForToggle = !hold
      permission.launch(Manifest.permission.RECORD_AUDIO)
    }
  }
  fun release() {
    controllerOwner = null
    if (held) {
      held = false
      voice.talk(false)
    }
  }
  DisposableEffect(voice, context) {
    val input = context.getSystemService(InputManager::class.java)
    val listener = object : InputManager.InputDeviceListener {
      override fun onInputDeviceAdded(deviceId: Int) = Unit
      override fun onInputDeviceChanged(deviceId: Int) = Unit
      override fun onInputDeviceRemoved(deviceId: Int) {
        if (controllerOwner == deviceId) release()
      }
    }
    input?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
    onDispose {
      input?.unregisterInputDeviceListener(listener)
      voice.talk(false)
    }
  }
  Text(stringResource(R.string.room_voice_title), style = MaterialTheme.typography.titleSmall)
  Text(stringResource(state.link.statusLabel()))
  state.speakingLabel(context)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
  TextButton(onClick = { voice.listen(state.link == VoiceLink.OFF) }) {
    Text(stringResource(if (state.link == VoiceLink.OFF) R.string.room_voice_listen_on else R.string.room_voice_listen_off))
  }
  val ready = state.link == VoiceLink.READY
  TextButton(enabled = ready, onClick = {
    if (state.requested) voice.talk(false) else startTalking(hold = false)
  }) {
    Text(stringResource(if (state.requested) R.string.room_voice_mic_off else R.string.room_voice_mic_on))
  }
  if (ready) {
    Box(Modifier
      .onPreviewKeyEvent { event ->
        if (event.key !in setOf(Key.ButtonA, Key.Enter, Key.DirectionCenter)) false
        else {
          if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            controllerOwner = event.nativeKeyEvent.deviceId
            startTalking(hold = true)
          }
          if (event.type == KeyEventType.KeyUp && event.nativeKeyEvent.deviceId == controllerOwner) release()
          true
        }
      }
      .onFocusChanged { if (!it.isFocused) release() }
      .focusable()
      .pointerInput(voice, grantedForToggle) {
        detectTapGestures(onPress = {
          startTalking(hold = true)
          try {
            tryAwaitRelease()
          } finally {
            release()
          }
        })
      }
      .padding(horizontal = 12.dp, vertical = 13.dp)) {
      Text(stringResource(R.string.room_voice_hold), color = MaterialTheme.colorScheme.primary)
    }
  }
  if (denied) Text(stringResource(R.string.room_voice_mic_denied))
}

internal fun RoomVoiceState.speakingLabel(context: Context): String? {
  if (link != VoiceLink.READY || speakers.isEmpty()) return null
  val names = speakers.filter(String::isNotBlank)
  return if (names.isEmpty()) context.getString(R.string.room_voice_speaking_generic)
    else context.getString(R.string.room_voice_speakers, names.joinToString())
}

internal fun VoiceLink.statusLabel() = when (this) {
  VoiceLink.OFF -> R.string.room_voice_off
  VoiceLink.CONNECTING -> R.string.room_voice_connecting
  VoiceLink.READY -> R.string.room_voice_ready
  VoiceLink.RECOVERING, VoiceLink.DISCONNECTED -> R.string.room_voice_recovering
}
