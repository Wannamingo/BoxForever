package com.rfandango.haku_x.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.hdd.DlcArchive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GameDlcDialog(title: String, titleId: String, onClose: () -> Unit) {
  val context = LocalContext.current
  val archive = remember(titleId) { DlcArchive(context, titleId) }
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var plan by remember { mutableStateOf<DlcArchive.Plan?>(null) }
  var notice by remember { mutableStateOf<String?>(null) }
  DisposableEffect(plan) {
    val selected = plan
    onDispose { selected?.close() }
  }
  fun failure(error: Throwable) {
    notice = context.getString(R.string.game_operation_failed, error.message ?: error.javaClass.simpleName)
  }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && !busy) {
      busy = true
      scope.launch {
        withContext(Dispatchers.IO) { runCatching { archive.inspect(uri) } }
          .onSuccess { plan = it; notice = null }.onFailure(::failure)
        busy = false
      }
    }
  }
  val selected = plan
  AlertDialog(onDismissRequest = { if (!busy) onClose() },
    title = { Text(stringResource(R.string.game_dlc_install)) },
    text = {
      Column {
        if (selected == null) Text(stringResource(R.string.game_dlc_pick_zip))
        else Text(stringResource(R.string.game_dlc_plan, title, titleId, selected.titles.size, selected.files))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it) }
      }
    },
    confirmButton = {
      TextButton(enabled = !busy, onClick = {
        if (selected == null) picker.launch(arrayOf("application/zip", "application/octet-stream"))
        else {
          busy = true
          scope.launch {
            withContext(Dispatchers.IO) { runCatching { archive.install(selected) } }
              .onSuccess { plan = null; notice = context.getString(R.string.game_dlc_complete) }
              .onFailure(::failure)
            busy = false
          }
        }
      }) { Text(stringResource(if (selected == null) R.string.game_dlc_choose else R.string.game_dlc_install)) }
    },
    dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(android.R.string.cancel)) } })
}
