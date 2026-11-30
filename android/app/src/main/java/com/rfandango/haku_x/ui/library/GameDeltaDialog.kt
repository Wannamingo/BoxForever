package com.rfandango.haku_x.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GameDeltaDialog(game: Game, disc: DiscInfo, onClose: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var path by remember(game.uri) { mutableStateOf("default.xbe") }
  var hash by remember(game.uri) { mutableStateOf(GameDelta.defaultHash(disc.titleId)) }
  var working by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && !working) {
      val target = path
      val expected = hash
      working = true
      scope.launch {
        val result = withContext(Dispatchers.IO) { runCatching { GameDelta.install(context, game, disc, target, expected, uri) } }
        notice = result.fold({ context.getString(R.string.game_xdelta_installed) },
          { context.getString(R.string.game_operation_failed, it.message ?: it.javaClass.simpleName) })
        working = false
      }
    }
  }
  AlertDialog(onDismissRequest = { if (!working) onClose() },
    title = { Text(stringResource(R.string.game_xdelta_install)) },
    text = {
      Column {
        OutlinedTextField(path, { path = it.take(250) }, singleLine = true, enabled = !working,
          label = { Text(stringResource(R.string.game_xdelta_target)) })
        OutlinedTextField(hash, { hash = it.take(66) }, singleLine = true, enabled = !working,
          label = { Text(stringResource(R.string.game_xdelta_checksum)) })
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it) }
      }
    },
    confirmButton = { TextButton(enabled = !working && hash.trim().length in setOf(40, 64), onClick = {
      choose.launch(arrayOf("*/*"))
    }) { Text(stringResource(R.string.game_xdelta_choose)) } },
    dismissButton = { TextButton(enabled = !working, onClick = onClose) { Text(stringResource(android.R.string.cancel)) } })
}
