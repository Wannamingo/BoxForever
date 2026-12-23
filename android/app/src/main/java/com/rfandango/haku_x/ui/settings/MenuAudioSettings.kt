package com.rfandango.haku_x.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.LocalMenuTick
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.MenuAudioStore
import com.rfandango.haku_x.ui.common.DeleteButton
import com.rfandango.haku_x.ui.common.SwitchItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MenuAudioSettings() {
  val context = LocalContext.current
  val store = remember(context) { MenuAudioStore(context) }
  val scope = rememberCoroutineScope()
  val tick = LocalMenuTick.current
  var music by remember { mutableStateOf(store.musicEnabled) }
  var sounds by remember { mutableStateOf(store.soundsEnabled) }
  var tracks by remember { mutableStateOf(store.tracks()) }
  var selected by remember { mutableStateOf(store.selected) }
  var choosing by remember { mutableStateOf(false) }
  var importing by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<Int?>(null) }
  val builtIn = stringResource(R.string.menu_audio_builtin)
  val importMp3 = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && !importing) {
      importing = true
      error = null
      scope.launch {
        try {
          val name = withContext(Dispatchers.IO) { store.importTrack(uri) }
          tracks = store.tracks()
          store.selected = name
          selected = name
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          error = R.string.menu_audio_import_error
        } finally {
          importing = false
        }
      }
    }
  }
  SettingsTarget(R.string.menu_audio_music) {
    SwitchItem(stringResource(R.string.menu_audio_music), null, music) {
      store.musicEnabled = it
      music = it
    }
  }
  SettingsTarget(R.string.menu_audio_track) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.menu_audio_track)) },
      supportingContent = { Text(selected ?: builtIn) },
      modifier = Modifier.centerAction { choosing = true },
    )
  }
  SettingsTarget(R.string.menu_audio_import) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.menu_audio_import)) },
      supportingContent = { (if (importing) R.string.menu_audio_importing else error)?.let { Text(stringResource(it)) } },
      modifier = if (importing) Modifier else Modifier.centerAction {
        importMp3.launch(arrayOf("audio/mpeg", "audio/mp3", "application/octet-stream"))
      },
    )
  }
  SettingsTarget(R.string.menu_audio_sounds) {
    SwitchItem(stringResource(R.string.menu_audio_sounds), null, sounds) {
      store.soundsEnabled = it
      sounds = it
    }
  }
  if (choosing) AlertDialog(
    onDismissRequest = { choosing = false },
    title = { Text(stringResource(R.string.menu_audio_track)) },
    text = {
      Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
        for (track in listOf<String?>(null) + tracks) {
          val active = selected == track
          ListItem(
            headlineContent = { Text(track ?: builtIn) },
            leadingContent = { RadioButton(selected = active, onClick = null) },
            trailingContent = track?.let { name ->
              { DeleteButton(onClick = {
                if (store.removeTrack(name)) {
                  tracks = store.tracks()
                  selected = store.selected
                } else error = R.string.menu_audio_remove_error
              }) }
            },
            modifier = Modifier.selectable(selected = active, role = Role.RadioButton, onClick = {
              store.selected = track
              selected = track
              choosing = false
              tick()
            }),
          )
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.common_back)) }
    },
  )
}
