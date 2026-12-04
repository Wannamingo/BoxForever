package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameDelta
import com.rfandango.haku_x.data.GamePatchFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GameDeltaDialog(game: Game, disc: DiscInfo, onClose: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var path by remember(game.uri) { mutableStateOf("default.xbe") }
  val suggestedHash = GameDelta.defaultHash(disc.titleId)
  var hash by remember(game.uri) { mutableStateOf(suggestedHash) }
  var selected by remember { mutableStateOf<Pair<Uri, GamePatchFormat>?>(null) }
  var working by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && !working) {
      working = true
      scope.launch {
        try {
          val result = withContext(Dispatchers.IO) { runCatching { GameDelta.format(context, uri) } }
          val format = result.getOrNull()
          selected = format?.let { uri to it }
          if (format == GamePatchFormat.BPS && hash == suggestedHash) hash = ""
          notice = when {
            result.isFailure -> context.getString(R.string.game_operation_failed, result.exceptionOrNull()?.message.orEmpty())
            format == null -> context.getString(R.string.game_patch_unsupported)
            else -> null
          }
        } finally { working = false }
      }
    }
  }
  val format = selected?.second
  val checksum = hash.trim()
  val validHash = checksum.length in setOf(40, 64) && checksum.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
  AlertDialog(onDismissRequest = { if (!working) onClose() },
    title = { Text(stringResource(R.string.game_xdelta_install)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        TextButton(enabled = !working, onClick = { choose.launch(arrayOf("*/*")) }) {
          Text(stringResource(R.string.game_xdelta_choose))
        }
        format?.let { Text(stringResource(R.string.game_patch_selected, it.label)) }
        OutlinedTextField(path, { path = it.take(250) }, singleLine = true, enabled = !working,
          label = { Text(stringResource(R.string.game_xdelta_target)) })
        OutlinedTextField(hash, { hash = it.take(66) }, singleLine = true, enabled = !working,
          label = { Text(stringResource(if (format == GamePatchFormat.BPS) R.string.game_patch_optional_checksum
            else R.string.game_xdelta_checksum)) })
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it) }
      }
    },
    confirmButton = { TextButton(enabled = !working && format != null && path.isNotBlank() &&
      (validHash || (format == GamePatchFormat.BPS && checksum.isEmpty())), onClick = {
        val (uri, patchFormat) = selected ?: return@TextButton
        val target = path
        working = true
        scope.launch {
          try {
            val result = withContext(Dispatchers.IO) {
              runCatching { GameDelta.install(context, game, disc, target, checksum, uri, patchFormat) }
            }
            notice = result.fold({
              selected = null
              context.getString(R.string.game_xdelta_installed)
            }, { context.getString(R.string.game_operation_failed, it.message ?: it.javaClass.simpleName) })
          } finally { working = false }
        }
      }) { Text(stringResource(R.string.game_patch_apply)) } },
    dismissButton = { TextButton(enabled = !working, onClick = onClose) { Text(stringResource(android.R.string.cancel)) } })
}
