package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.hdd.GameTransfer
import com.rfandango.haku_x.ui.common.SwitchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GameTransferDialog(game: Game, disc: DiscInfo, onClose: () -> Unit) {
  val context = LocalContext.current
  val service = remember(game.uri, disc.release) { GameTransfer(context, disc, game.title) }
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  var plan by remember { mutableStateOf<GameTransfer.Plan?>(null) }
  var selection by remember { mutableStateOf(GameTransfer.Parts(false, false, emptySet(), true)) }
  var revision by remember { mutableStateOf(0) }
  val available by produceState<GameTransfer.Parts?>(null, revision) {
    value = withContext(Dispatchers.IO) { service.available() }
  }
  DisposableEffect(plan) {
    val staged = plan
    onDispose {
      if (staged != null) Thread { staged.close() }.start()
    }
  }

  fun perform(action: () -> Unit) {
    if (busy) return
    busy = true
    scope.launch {
      val success = withContext(Dispatchers.IO) { runCatching(action) }
      notice = success.fold({ context.getString(R.string.game_transfer_done) },
        { context.getString(R.string.game_operation_failed, it.message ?: it.javaClass.simpleName) })
      busy = false
      revision++
    }
  }

  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
    if (uri != null) {
      val parts = selection
      perform { context.contentResolver.openOutputStream(uri, "wt")!!.use { service.write(it, parts) } }
    }
  }
  val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri != null && !busy) {
      busy = true
      notice = null
      scope.launch {
        val inspected = withContext(Dispatchers.IO) {
          runCatching { context.contentResolver.openInputStream(uri)!!.use(service::inspect) }
        }
        inspected.onSuccess {
          plan = it
          selection = it.parts.copy(slots = it.parts.slots - it.occupied - it.protected)
        }.onFailure { notice = context.getString(R.string.game_operation_failed, it.message ?: it.javaClass.simpleName) }
        busy = false
      }
    }
  }
  val incoming = plan
  val components = incoming?.parts ?: available
  AlertDialog(
    onDismissRequest = { if (!busy) onClose() },
    title = {
      Text(stringResource(if (incoming == null) R.string.game_transfer_title else R.string.game_transfer_import_title))
    },
    text = {
      Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.game_transfer_edition, incoming?.title ?: game.title, disc.titleIdText, disc.version))
        notice?.let { Text(it) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (components != null) {
          if (components.udata) SwitchItem(stringResource(R.string.game_transfer_udata), "",
            selection.udata, onChange = { selection = selection.copy(udata = it) })
          if (components.tdata) SwitchItem(stringResource(R.string.game_transfer_tdata), "",
            selection.tdata, onChange = { selection = selection.copy(tdata = it) })
          for (slot in components.slots.sorted()) {
            val label = SaveStateStore.label(context, slot)
            val locked = slot in incoming?.protected.orEmpty()
            val atDestination = slot in incoming?.occupied.orEmpty()
            if (locked) Text(stringResource(R.string.game_transfer_protected, label))
            else SwitchItem(if (atDestination) stringResource(R.string.game_transfer_replace, label) else label, "",
              slot in selection.slots, onChange = {
                selection = selection.copy(slots = if (it) selection.slots + slot else selection.slots - slot)
              })
          }
          if (components.profile) SwitchItem(stringResource(R.string.game_transfer_profile), "",
            selection.profile, onChange = { selection = selection.copy(profile = it) })
          if (incoming != null) Text(stringResource(R.string.game_transfer_merge_hint))
        }
      }
    },
    confirmButton = {
      TextButton(enabled = !busy && components != null && selection.any, onClick = {
        if (incoming == null) {
          val safe = game.title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().take(60)
          export.launch(safe + "-" + disc.titleIdText + "-" + disc.version + ".zip")
        } else {
          val selected = selection
          perform { service.restore(incoming, selected, incoming.occupied) }
        }
      }) { Text(stringResource(if (incoming == null) R.string.game_transfer_export else R.string.game_transfer_apply)) }
    },
    dismissButton = {
      if (incoming == null) TextButton(enabled = !busy, onClick = {
        import.launch(arrayOf("application/zip", "application/octet-stream"))
      }) { Text(stringResource(R.string.game_transfer_import)) }
      TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(android.R.string.cancel)) }
    },
  )
}
