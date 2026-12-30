package com.rfandango.haku_x.ui.library

import android.net.Uri
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.JmpPatch
import com.rfandango.haku_x.data.JmpIndex
import com.rfandango.haku_x.data.JmpCatalog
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
internal fun GameDeltaDialog(game: Game, disc: DiscInfo,
  remote: JmpIndex.Row? = null, catalog: JmpCatalog? = null, index: JmpIndex? = null, onClose: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var path by remember(game.uri) { mutableStateOf("default.xbe") }
  val suggestedHash = GameDelta.defaultHash(disc.titleId)
  var hash by remember(game.uri) { mutableStateOf(suggestedHash) }
  var selected by remember { mutableStateOf<Pair<Uri, GamePatchFormat>?>(null) }
  var preview by remember { mutableStateOf<GameDelta.Preview?>(null) }
  var enabled by remember { mutableStateOf<Set<Int>>(emptySet()) }
  var confirmed by remember { mutableStateOf(false) }
  var working by remember { mutableStateOf(remote != null) }
  var installed by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && !working) {
      working = true
      scope.launch {
        try {
          val result = withContext(Dispatchers.IO) {
            runCatching {
              val kind = GameDelta.format(context, uri)
              kind to if (kind == GamePatchFormat.JMP) GameDelta.preview(context, uri, game, disc) else null
            }
          }
          installed = false
          preview = result.getOrNull()?.second
          enabled = preview?.patch?.defaults.orEmpty()
          confirmed = false
          val format = result.getOrNull()?.first
          selected = format?.let { uri to it }
          if (format == GamePatchFormat.BPS && hash == suggestedHash) hash = ""
          notice = when {
            result.isFailure -> context.patchFailure(result.exceptionOrNull()!!)
            format == null -> context.getString(R.string.game_patch_unsupported)
            else -> null
          }
        } finally { working = false }
      }
    }
  }
  if (remote != null) LaunchedEffect(remote) {
    try {
      val patch = withContext(Dispatchers.IO) {
        runCatching { requireNotNull(catalog).download(requireNotNull(index), remote) }.getOrNull()
      }
      if (patch == null) {
        notice = context.getString(R.string.jmp_download_failed)
      } else {
        val result = withContext(Dispatchers.IO) { runCatching { GameDelta.preview(context, game, disc, patch, remote) } }
        preview = result.getOrNull()
        enabled = preview?.patch?.defaults.orEmpty()
        notice = result.exceptionOrNull()?.let { context.patchFailure(it) }
      }
    } finally { working = false }
  }
  val format = if (preview != null) GamePatchFormat.JMP else selected?.second
  val checksum = hash.trim()
  val validHash = checksum.length in setOf(40, 64) && checksum.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
  val jmp = preview
  val needsCheck = jmp != null && (jmp.patch.needsConfirmation || jmp.conflicts.isNotEmpty())
  val scroll = rememberScrollState()
  LaunchedEffect(working, notice, preview) {
    if (working || notice != null || preview != null) scroll.scrollTo(0)
  }
  AlertDialog(onDismissRequest = { if (!working) onClose() },
    title = { Text(stringResource(if (remote == null) R.string.jmp_import else R.string.jmp_install)) },
    text = {
      Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        else notice?.let {
          Text(it, color = if (installed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium)
        }
        if (remote == null) TextButton(enabled = !working, onClick = { choose.launch(arrayOf("*/*")) }) {
          Text(stringResource(R.string.game_xdelta_choose))
        }
        if (jmp != null) {
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val patch = jmp.patch
            Text(patch.title.ifBlank { game.title }, style = MaterialTheme.typography.titleMedium)
            Text(listOf("JMP", patch.region, patch.version, patch.author).filter { it.isNotBlank() }.joinToString(" · "))
            Text("default.xbe · " + disc.titleIdText + "." + disc.version + " · CRC32 %08X".format(jmp.crc),
              style = MaterialTheme.typography.bodySmall)
            if (remote != null) Text(remote.name, style = MaterialTheme.typography.bodySmall)
            if (jmp.replacing) Text(stringResource(R.string.jmp_replacing))
            if (patch.notes.isNotBlank()) Text(patch.notes, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.jmp_offline), color = MaterialTheme.colorScheme.error)
            if (patch.needsConfirmation) Text(stringResource(R.string.jmp_unverified))
            if (jmp.conflicts.isNotEmpty()) Text(stringResource(R.string.jmp_conflict, jmp.conflicts.joinToString()),
              color = MaterialTheme.colorScheme.error)
            if (needsCheck) PatchOption(stringResource(R.string.jmp_confirm), confirmed, !working) { confirmed = it }
            Text(stringResource(R.string.jmp_records, enabled.size, patch.records.size),
              style = MaterialTheme.typography.titleSmall)
            patch.records.forEachIndexed { index, record ->
              PatchOption("#" + (index + 1) + "  " + record.label, index in enabled, !working) {
                enabled = if (it) enabled + index else enabled - index
                notice = null
              }
            }
          }
        } else if (!installed && format != null) {
          Text(stringResource(R.string.game_patch_selected, format.label))
          OutlinedTextField(path, { path = it.take(250) }, singleLine = true, enabled = !working,
            label = { Text(stringResource(R.string.game_xdelta_target)) })
          OutlinedTextField(hash, { hash = it.take(66) }, singleLine = true, enabled = !working,
            label = { Text(stringResource(if (format == GamePatchFormat.BPS) R.string.game_patch_optional_checksum
              else R.string.game_xdelta_checksum)) })
        }
        if (format == null && !working && notice == null) {
          Text(stringResource(R.string.jmp_summary), style = MaterialTheme.typography.bodySmall)
        }
      }
    },
    confirmButton = { if (installed) TextButton(onClick = onClose) { Text(stringResource(android.R.string.ok)) }
      else TextButton(enabled = !working && format != null &&
      (if (jmp != null) enabled.isNotEmpty() && (!needsCheck || confirmed)
       else path.isNotBlank() && (validHash || (format == GamePatchFormat.BPS && checksum.isEmpty()))), onClick = {
        val local = selected
        if (jmp == null && local == null) return@TextButton
        val target = path
        val options = enabled
        val consent = confirmed
        working = true
        scope.launch {
          try {
            val result = withContext(Dispatchers.IO) {
              runCatching {
                if (jmp != null) GameDelta.installJmp(context, game, disc, jmp, options, consent)
                else if (local != null) GameDelta.install(context, game, disc, target, checksum, local.first, local.second)
              }
            }
            notice = result.fold({
              selected = null
              installed = true
              preview = null
              context.getString(R.string.game_xdelta_installed)
            }, { context.patchFailure(it) })
          } finally { working = false }
        }
      }) { Text(stringResource(R.string.game_patch_apply)) } },
    dismissButton = { if (!installed) TextButton(enabled = !working, onClick = onClose) { Text(stringResource(android.R.string.cancel)) } })
}

@Composable
private fun PatchOption(label: String, checked: Boolean, editable: Boolean, change: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = editable, role = Role.Checkbox, onValueChange = change),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Checkbox(checked, onCheckedChange = null, enabled = editable)
    Text(label, style = MaterialTheme.typography.bodyMedium)
  }
}

private fun Context.patchFailure(error: Throwable): String {
  if (error !is JmpPatch.Invalid) return getString(R.string.game_operation_failed, error.message ?: error.javaClass.simpleName)
  val message = when (error.problem) {
    JmpPatch.Problem.FORMAT -> R.string.jmp_invalid
    JmpPatch.Problem.TITLE -> R.string.jmp_title
    JmpPatch.Problem.REGION -> R.string.jmp_region
    JmpPatch.Problem.CRC -> R.string.jmp_crc
    JmpPatch.Problem.LIMIT -> R.string.jmp_limit
    JmpPatch.Problem.MATCH -> R.string.jmp_match
    JmpPatch.Problem.RANGE -> R.string.jmp_range
    JmpPatch.Problem.IMAGE -> R.string.jmp_image
    JmpPatch.Problem.EMPTY -> R.string.jmp_empty
    JmpPatch.Problem.CHANGED -> R.string.jmp_changed
  }
  return (if (error.record == 0) "" else "#" + error.record + " · ") + getString(message)
}
