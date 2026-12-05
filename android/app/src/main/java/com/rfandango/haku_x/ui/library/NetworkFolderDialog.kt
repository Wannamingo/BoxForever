package com.rfandango.haku_x.ui.library

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.NetworkDisc
import com.rfandango.haku_x.data.HostAccessDenied
import com.rfandango.haku_x.data.NetworkFolder
import com.rfandango.haku_x.data.NetworkFolderKind
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.SmbFolderException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NetworkFolderDialog(onClose: () -> Unit, onSaved: () -> Unit, editing: NetworkFolder? = null) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var kind by remember { mutableStateOf(editing?.kind ?: NetworkFolderKind.HOST) }
  var address by remember(kind) { mutableStateOf("") }
  var user by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var errorMessage by remember { mutableStateOf<Int?>(null) }
  val smb = kind == NetworkFolderKind.SMB
  val host = kind == NetworkFolderKind.HOST
  val selected = editing ?: remember(address, kind) { NetworkFolder.parse(address, kind) }
  AlertDialog(
    onDismissRequest = { if (!busy) onClose() },
    title = { Text(stringResource(if (editing == null) R.string.network_folder_add else R.string.network_folder_edit_login)) },
    text = {
      Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (editing == null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          FilterChip(host, { kind = NetworkFolderKind.HOST; errorMessage = null }, enabled = !busy,
            label = { Text("BoxForever Host") })
          FilterChip(smb, { kind = NetworkFolderKind.SMB; errorMessage = null }, enabled = !busy, label = { Text("SMB") })
          if (BuildConfig.HTTP_XISO_PROTOTYPE) FilterChip(kind == NetworkFolderKind.HTTP,
            { kind = NetworkFolderKind.HTTP; errorMessage = null }, enabled = !busy,
            label = { Text(stringResource(R.string.network_folder_range)) })
        }
        if (editing == null) {
          OutlinedTextField(address, { address = it.take(2048); errorMessage = null }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, isError = address.isNotBlank() && selected == null,
            label = { Text(stringResource(when {
              smb -> R.string.network_folder_address
              host -> R.string.network_host_address
              else -> R.string.network_disc_range_address
            })) },
            placeholder = { Text(when {
              smb -> "smb://PC/Games"
              host -> "https://pc.example.ts.net:8443/boxforever"
              else -> "https://pc.example/game.xiso"
            }) },
            supportingText = when {
              smb -> {{ Text(stringResource(R.string.network_folder_unc_hint, "\\\\PC\\Games")) }}
              host -> {{ Text(stringResource(R.string.network_host_hint)) }}
              else -> null
            })
        } else Text(editing.label, style = MaterialTheme.typography.titleSmall)
        if (smb) {
          OutlinedTextField(user, { user = it.take(256); errorMessage = null }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.network_folder_user)) })
          OutlinedTextField(password, { password = it.take(1024); errorMessage = null }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.network_folder_password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = if (editing != null) {{ Text(stringResource(R.string.network_folder_edit_login_hint)) }} else null)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        errorMessage?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
      }
    },
    confirmButton = {
      TextButton(enabled = selected != null && !busy && (!smb || user.isNotBlank() || password.isEmpty()), onClick = {
        val folder = selected ?: return@TextButton
        val account = if (smb) user.trim() else ""
        val secret = if (smb && account.isNotEmpty()) password else ""
        busy = true
        errorMessage = null
        scope.launch {
          try {
            val result = withContext(Dispatchers.IO) {
              var checked = false
              runCatching {
                NetworkDisc.checkFolder(folder, account, secret)
                checked = true
                NetworkFolders(context).save(folder, account, secret)
              }.onFailure { failure ->
                val origin = failure.stackTrace.firstOrNull()
                val type = (failure as? SmbFolderException)?.diagnostic
                  ?: "${failure.javaClass.simpleName}@${origin?.className}.${origin?.methodName}:${origin?.lineNumber}"
                Log.i("hakuX-net-disc", "${folder.kind} ${if (checked) "store" else "open"} failed: $type")
              }
            }
            if (result.isSuccess) {
              password = ""
              onSaved()
            } else errorMessage = networkFolderError(result.exceptionOrNull(), kind)
          } finally { busy = false }
        }
      }) { Text(stringResource(R.string.network_folder_connect)) }
    },
    dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text(stringResource(android.R.string.cancel)) } },
  )
}

private fun networkFolderError(error: Throwable?, kind: NetworkFolderKind): Int = when ((error as? SmbFolderException)?.reason) {
  SmbFolderException.Reason.CONNECTION -> R.string.network_folder_host_unreachable
  SmbFolderException.Reason.LOGIN -> R.string.network_folder_login_rejected
  SmbFolderException.Reason.PERMISSION -> R.string.network_folder_read_denied
  SmbFolderException.Reason.PATH -> R.string.network_folder_path_missing
  else -> when {
    error is HostAccessDenied -> R.string.network_host_login_rejected
    kind == NetworkFolderKind.HOST -> R.string.network_host_unreachable
    kind == NetworkFolderKind.SMB -> R.string.network_folder_connect_failed
    else -> R.string.network_disc_bad_response
  }
}

@Composable
internal fun NetworkFolderList(onClose: () -> Unit, onChanged: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember { NetworkFolders(context) }
  var folders by remember { mutableStateOf(runCatching(store::list).getOrDefault(emptyList())) }
  var removing by remember { mutableStateOf<NetworkFolder?>(null) }
  var editing by remember { mutableStateOf<NetworkFolder?>(null) }
  var error by remember { mutableStateOf(false) }
  editing?.let { folder ->
    NetworkFolderDialog(onClose = { editing = null }, onSaved = { editing = null; onChanged() }, editing = folder)
    return
  }
  AlertDialog(
    onDismissRequest = onClose,
    title = { Text(stringResource(R.string.network_folder_list)) },
    text = {
      Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
        for (folder in folders) {
          Column(Modifier.fillMaxWidth()) {
            Text(folder.label, style = MaterialTheme.typography.titleSmall)
            Row {
              if (folder.kind == NetworkFolderKind.SMB) {
                TextButton(onClick = { editing = folder }) { Text(stringResource(R.string.network_folder_edit_login)) }
              }
              TextButton(onClick = { removing = folder }) { Text(stringResource(R.string.network_folder_remove)) }
            }
          }
        }
        if (folders.isEmpty()) Text(stringResource(R.string.network_folder_empty))
        if (error) Text(stringResource(R.string.extra_save_failed), color = MaterialTheme.colorScheme.error)
      }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.ok)) } },
  )
  removing?.let { folder ->
    com.rfandango.haku_x.ui.common.ConfirmDialog(
      title = stringResource(R.string.network_folder_remove),
      text = folder.label,
      confirm = stringResource(R.string.network_folder_remove),
      onDismiss = { removing = null },
      onConfirm = {
        removing = null
        scope.launch {
          val result = withContext(Dispatchers.IO) { runCatching { store.remove(folder); store.list() } }
          result.onSuccess { folders = it; onChanged() }.onFailure { error = true }
        }
      },
    )
  }
}
