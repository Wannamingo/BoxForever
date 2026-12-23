package com.rfandango.haku_x.ui.settings

import android.widget.Toast
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.FastForwardEffects
import com.rfandango.haku_x.data.FastForwardSound
import com.rfandango.haku_x.data.MenuAudioStore
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.SwitchItem

@Composable
internal fun FastForwardEffectsSettings(store: ExperienceStore) {
  val context = LocalContext.current
  val library = remember(context) { MenuAudioStore(context) }
  var effects by remember(store) { mutableStateOf(store.fastForwardEffects()) }
  var choosingSound by remember { mutableStateOf(false) }
  var choosingTrack by remember { mutableStateOf(false) }
  val tracks = remember(library) { library.tracks() }
  val selected = effects.track?.takeIf { it in tracks }

  fun save(value: FastForwardEffects) {
    runCatching { store.setFastForwardEffects(value) }.onSuccess { effects = value }
      .onFailure { Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
  }

  SettingsTarget(R.string.fast_forward_sound) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.fast_forward_sound)) },
      supportingContent = { Text(stringResource(effects.sound.label)) },
      modifier = Modifier.centerAction { choosingSound = true },
    )
  }
  if (effects.sound == FastForwardSound.MUSIC) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.fast_forward_track)) },
      supportingContent = {
        Text(selected ?: stringResource(
          if (tracks.isEmpty()) R.string.fast_forward_track_hint else R.string.fast_forward_track_choose))
      },
      modifier = if (tracks.isEmpty()) Modifier else Modifier.centerAction { choosingTrack = true },
    )
  }
  SettingsTarget(R.string.fast_forward_vhs) {
    SwitchItem(stringResource(R.string.fast_forward_vhs), null, effects.vhs) {
      save(effects.copy(vhs = it))
    }
  }
  if (choosingSound) ChoiceDialog(
    title = stringResource(R.string.fast_forward_sound),
    options = FastForwardSound.entries.map { it to stringResource(it.label) },
    current = effects.sound,
    onPick = {
      save(effects.copy(sound = it))
      choosingSound = false
    },
    onDismiss = { choosingSound = false },
  )
  if (choosingTrack) ChoiceDialog(
    title = stringResource(R.string.fast_forward_track),
    options = tracks.map { it as String? to it },
    current = selected,
    onPick = {
      save(effects.copy(track = it))
      choosingTrack = false
    },
    onDismiss = { choosingTrack = false },
  )
}
