package com.rfandango.haku_x.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.SlangPresets
import com.rfandango.haku_x.data.Storage
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.Hint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SlangShaderSettings(gameKey: String?) {
  val context = LocalContext.current
  val store = remember { ExperienceStore(context) }
  val library = remember { SlangPresets(context) }
  val scope = rememberCoroutineScope()
  var revision by remember { mutableIntStateOf(0) }
  var busy by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf(false) }
  var cleanupFinished by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var parentOf by rememberSaveable { mutableStateOf<String?>(null) }
  var skipped by rememberSaveable { mutableIntStateOf(0) }
  var choosing by remember { mutableStateOf<List<SlangPresets.Preset>?>(null) }
  var choosingDeletion by remember { mutableStateOf(false) }
  var pendingDeletion by remember { mutableStateOf<SlangPresets.Preset?>(null) }
  var confirmingCleanup by remember { mutableStateOf(false) }
  var installed by remember { mutableStateOf(emptyList<SlangPresets.Preset>()) }
  val selected = remember(gameKey, revision) { store.slangPreset(gameKey) }
  val own = remember(gameKey, revision) { store.ownSlangPreset(gameKey) }
  LaunchedEffect(revision, selected) {
    try {
      installed = withContext(Dispatchers.IO) { library.installed(selected) }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      error = context.getString(R.string.slang_library_unavailable)
    }
  }
  fun select(id: String?) {
    try {
      library.select(store, gameKey, id)
      error = null
      revision++
    } catch (e: Exception) {
      error = context.getString(R.string.slang_import_error, e.localizedMessage.orEmpty())
    }
  }
  fun importPreset(uri: Uri?, folder: Boolean, inside: String? = null) {
    if (uri == null) return
    scope.launch {
      busy = true
      error = null
      cleanupFinished = false
      try {
        val imported = withContext(Dispatchers.IO) {
          if (folder) library.importFolder(context, uri, inside).also {
            if (it.parentOf == null) Storage.persistPermission(context, uri, write = false)
          }
          else {
            val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot open ZIP")
            input.use(library::importZip)
          }
        }
        parentOf = imported.parentOf
        skipped = imported.skipped
        if (imported.presets.size == 1) select(imported.presets.single().id)
        else if (imported.presets.isNotEmpty()) choosing = imported.presets
        revision++
      } catch (e: CancellationException) {
        throw e
      } catch (e: SlangPresets.MissingPresetFolder) {
        error = context.getString(R.string.slang_parent_wrong, e.folderName)
      } catch (e: Exception) {
        error = context.getString(R.string.slang_import_error, e.localizedMessage.orEmpty())
      } finally {
        busy = false
      }
    }
  }
  fun remove(preset: SlangPresets.Preset?) {
    scope.launch {
      busy = true
      deleting = true
      error = null
      cleanupFinished = false
      try {
        withContext(Dispatchers.IO) {
          if (preset == null) library.deleteAll(store::removeAllImportedSlangPresets)
          else store.removeSlangPresets(library.deletePreset(preset.id))
        }
        if (preset == null) {
          installed = emptyList()
          parentOf = null
          skipped = 0
          cleanupFinished = true
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        error = context.getString(R.string.slang_delete_failed)
      } finally {
        revision++
        deleting = false
        busy = false
      }
    }
  }
  val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importPreset(it, false) }
  val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { importPreset(it, true) }
  val pickParent = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    parentOf?.let { importPreset(uri, true, it) }
  }
  val label = installed.firstOrNull { it.id == selected }?.label
    ?: stringResource(if (selected == null || selected == SlangPresets.BUILTIN) R.string.slang_builtin else R.string.slang_missing)
  ListItem(headlineContent = { Text(stringResource(R.string.slang_title)) },
    supportingContent = { Text(label) }, modifier = Modifier.clickable(enabled = !busy) { choosing = installed })
  TextButton(onClick = { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
    enabled = !busy) { Text(stringResource(R.string.slang_import_zip)) }
  TextButton(onClick = { pickFolder.launch(null) }, enabled = !busy) { Text(stringResource(R.string.slang_import_folder)) }
  parentOf?.let { child ->
    Hint(stringResource(R.string.slang_parent_needed, child))
    TextButton(onClick = { pickParent.launch(null) }, enabled = !busy) { Text(stringResource(R.string.slang_parent_choose)) }
  }
  if (skipped > 0) Hint(stringResource(R.string.slang_import_skipped, skipped))
  if (installed.isNotEmpty()) {
    TextButton(onClick = { choosingDeletion = true }, enabled = !busy) { Text(stringResource(R.string.slang_delete_pick)) }
  }
  TextButton(onClick = { confirmingCleanup = true }, enabled = !busy) {
    Text(stringResource(R.string.slang_delete_all))
  }
  if (busy) Hint(stringResource(if (deleting) R.string.slang_deleting else R.string.slang_importing))
  if (cleanupFinished) Hint(stringResource(R.string.slang_deleted_all))
  error?.let { Hint(it) }
  choosing?.let { presets ->
    val inherit = if (gameKey == null) emptyList() else listOf(null to stringResource(R.string.extra_picture_use_global_value))
    val values = inherit + listOf(SlangPresets.BUILTIN to stringResource(R.string.slang_builtin)) +
      presets.map { it.id to it.label }
    ChoiceDialog(title = stringResource(R.string.slang_title), options = values,
      current = own ?: if (gameKey == null) SlangPresets.BUILTIN else null,
      onPick = { select(it); choosing = null }, onDismiss = { choosing = null })
  }
  if (choosingDeletion) {
    ChoiceDialog(title = stringResource(R.string.slang_delete_pick), options = installed.map { it.id to it.label },
      current = "", onPick = { id ->
        pendingDeletion = installed.firstOrNull { it.id == id }
        choosingDeletion = false
      }, onDismiss = { choosingDeletion = false })
  }
  pendingDeletion?.let { preset ->
    ConfirmDialog(title = stringResource(R.string.slang_delete_pick),
      text = stringResource(R.string.slang_delete_confirm, preset.label), confirm = stringResource(R.string.common_delete),
      onDismiss = { pendingDeletion = null }, onConfirm = {
        pendingDeletion = null
        remove(preset)
      })
  }
  if (confirmingCleanup) {
    ConfirmDialog(title = stringResource(R.string.slang_delete_all),
      text = stringResource(R.string.slang_delete_all_confirm), confirm = stringResource(R.string.common_delete),
      onDismiss = { confirmingCleanup = false }, onConfirm = {
        confirmingCleanup = false
        remove(null)
      })
  }
}
