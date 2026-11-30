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
import com.rfandango.haku_x.data.HdTexturePack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GameHdTextureDialog(gameKey: String, onClose: () -> Unit) {
  val context = LocalContext.current
  val pack = remember(gameKey) { HdTexturePack(context, gameKey) }
  val scope = rememberCoroutineScope()
  var enabled by remember(pack) { mutableStateOf(pack.enabled) }
  var installed by remember(pack) { mutableStateOf(pack.installed) }
  var busy by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  fun failure(error: Throwable) {
    notice = context.getString(R.string.game_operation_failed, error.message ?: error.javaClass.simpleName)
  }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && !busy) {
      busy = true
      scope.launch {
        withContext(Dispatchers.IO) { runCatching { pack.install(uri) } }.onSuccess {
          installed = true
          enabled = true
          notice = context.resources.getQuantityString(R.plurals.game_hd_textures_imported, it, it)
        }.onFailure(::failure)
        busy = false
      }
    }
  }
  AlertDialog(onDismissRequest = { if (!busy) onClose() },
    title = { Text(stringResource(R.string.game_hd_textures)) },
    text = {
      Column {
        Text(stringResource(R.string.game_hd_textures_details))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it) }
      }
    },
    confirmButton = {
      if (installed) TextButton(enabled = !busy, onClick = {
        scope.launch {
          busy = true
          val value = !enabled
          withContext(Dispatchers.IO) { runCatching { pack.setEnabled(value) } }.onSuccess {
            enabled = value
            notice = context.getString(R.string.game_hd_textures_restart)
          }.onFailure(::failure)
          busy = false
        }
      }) {
        Text(stringResource(if (enabled) R.string.game_hd_textures_disable else R.string.game_hd_textures_enable))
      }
    },
    dismissButton = {
      TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream")) }) {
        Text(stringResource(R.string.game_hd_textures_choose))
      }
      TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(android.R.string.cancel)) }
    })
}
