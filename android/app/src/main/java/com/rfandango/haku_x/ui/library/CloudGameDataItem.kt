package com.rfandango.haku_x.ui.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.CloudGameData
import com.rfandango.haku_x.ui.common.ActionItem
import com.rfandango.haku_x.ui.common.SwitchItem
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CloudGameDataItem(id: String) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val states by CloudGameData.status.collectAsState()
  val state = states[id]
  var enabled by remember(id) { mutableStateOf(CloudGameData.enabled(context, id)) }
  var working by remember(id) { mutableStateOf(false) }
  var selected by remember(id) { mutableStateOf<Pair<CloudGameData.Version, CloudGameData.Status>?>(null) }
  val summary = when (if (enabled) state?.phase ?: CloudGameData.Phase.PENDING else null) {
    CloudGameData.Phase.CONFLICT -> R.string.udata_cloud_conflict
    CloudGameData.Phase.CURRENT -> R.string.udata_cloud_current
    CloudGameData.Phase.PENDING -> R.string.udata_cloud_pending
    CloudGameData.Phase.SIGN_IN -> R.string.udata_cloud_sign_in
    null -> R.string.udata_cloud_hint
  }
  SwitchItem(stringResource(R.string.udata_cloud_title), stringResource(summary), enabled) { newValue ->
    CloudGameData.setEnabled(context, id, newValue)
    enabled = newValue
  }
  if (!enabled) return
  ActionItem(stringResource(R.string.state_cloud_sync), null, null, enabled = !working) {
    scope.launch {
      working = true
      withContext(Dispatchers.IO) { CloudGameData.sync(context, id) }
      working = false
    }
  }
  if (state?.phase == CloudGameData.Phase.CONFLICT) {
    for (version in state.choices) {
      val label = listOfNotNull(DateFormat.getDateTimeInstance().format(Date(version.time)),
        version.device?.takeIf(String::isNotBlank)).joinToString(" · ")
      val location = if (state.local == version.state) R.string.udata_cloud_local else R.string.udata_cloud_remote
      ActionItem(label, stringResource(location), null, enabled = !working) { selected = version to state }
    }
  }
  selected?.let { (version, displayed) ->
    AlertDialog(onDismissRequest = { selected = null }, title = { Text(stringResource(R.string.udata_cloud_use)) },
      text = { Text(stringResource(R.string.udata_cloud_keep_both)) },
      confirmButton = {
        TextButton(onClick = {
          selected = null
          scope.launch {
            working = true
            withContext(Dispatchers.IO) { CloudGameData.choose(context, id, version, displayed) }
            working = false
          }
        }) { Text(stringResource(android.R.string.ok)) }
      }, dismissButton = {
        TextButton(onClick = { selected = null }) { Text(stringResource(android.R.string.cancel)) }
      })
  }
}
