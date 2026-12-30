package com.rfandango.haku_x.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import kotlin.math.roundToInt

@Composable
internal fun FrameRateLimitDialog(
  value: Int,
  inherited: Int? = null,
  onPick: (Int?) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val title = stringResource(R.string.settings_fps_limit)
  val initial = value.takeIf { it > 0 } ?: 120
  var draft by remember(value) { mutableIntStateOf((initial.coerceIn(30, 120) / 5f).roundToInt() * 5) }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = {
      Column {
        IntSettingSlider(title, draft, 30..120, { context.getString(R.string.settings_fps_value, it) }, step = 5) {
          draft = it
        }
        TextButton(onClick = { onPick(0) }) { Text(stringResource(R.string.settings_fps_no_limit)) }
        if (inherited != null) {
          val label = fpsLimitLabel(inherited)
          TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.game_settings_global, label)) }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = { onPick(draft) }) { Text(stringResource(R.string.overlay_editor_done)) }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
    },
  )
}
