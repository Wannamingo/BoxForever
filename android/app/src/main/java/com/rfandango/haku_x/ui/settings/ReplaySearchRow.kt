package com.rfandango.haku_x.ui.settings

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.GameRestart
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.CalibrationStore

internal val replayCommandEntry = SettingsEntry(
  R.string.ux_clip_command, SettingsCategory.CONTROLS, "clip replay last seconds video клип запись видеоповтор последние",
  R.string.ux_clip_search_path,
)

@Composable
internal fun ReplaySearchRow(gameKey: String? = null) {
  val context = LocalContext.current
  val focus = remember { FocusRequester() }
  var help by remember { mutableStateOf(false) }
  val supported = Build.VERSION.SDK_INT >= 29
  val run = {
    val current = CalibrationStore.activeGame(context)
    if (!supported || current == null || gameKey != null && gameKey != current ||
        !GameRestart.replay(context, current)) help = true
  }
  SettingsTarget(R.string.ux_clip_command, focus) {
    ListItem(headlineContent = { Text(stringResource(R.string.ux_clip_command)) },
      supportingContent = {
        Text(stringResource(if (supported) R.string.ux_clip_search_path else R.string.replay_requires_android10))
      }, modifier = Modifier.settingsActionFocus(focus, run).clickable(onClick = run))
  }
  if (help) androidx.compose.material3.AlertDialog(
    onDismissRequest = { help = false },
    title = { Text(stringResource(R.string.ux_clip_command)) },
    text = { Text(stringResource(if (supported) R.string.ux_clip_closed else R.string.replay_requires_android10)) },
    confirmButton = { androidx.compose.material3.TextButton(onClick = { help = false }) {
      Text(stringResource(android.R.string.ok))
    } },
  )
}
