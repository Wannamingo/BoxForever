package com.rfandango.haku_x.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.LegacyMigration.DiskMode
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.theme.AppTheme
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun LegacyMigrationWizard(onClose: () -> Unit, addFolder: () -> Unit, folderCount: Int,
  model: LegacyMigrationViewModel = viewModel()) {
  val state by model.state.collectAsState()
  val context = LocalContext.current
  val activity = LocalActivity.current
  LaunchedEffect(model) { model.open() }
  val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::readArchive) }
  val jsonPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(model::readSettings) }
  val safetyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) model.apply(it) }
  fun close() {
    if (state.work != null) return
    val settingsRestored = state.result?.settings == true
    model.close()
    onClose()
    if (settingsRestored) {
      AppTheme.load(context)
      activity?.recreate()
    }
  }

  val result = state.result
  if (result != null) {
    AlertDialog(onDismissRequest = ::close, title = { Text(stringResource(R.string.migration_completed)) },
      text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          if (result.slots > 0) Text(stringResource(R.string.migration_completed_slots, result.slots))
          if (result.hddRestored) Text(stringResource(R.string.migration_completed_hdd))
          if (result.mergedFolders > 0) Text(stringResource(R.string.migration_completed_folders, result.mergedFolders))
          if (result.settings) Text(stringResource(R.string.migration_completed_settings))
          result.safetyCopy?.let { Text(stringResource(R.string.migration_saved_copy, it)) }
          Hint(stringResource(R.string.migration_folder_help))
          Text(stringResource(R.string.ux_folder_count, folderCount))
          TextButton(onClick = addFolder) { Text(stringResource(R.string.settings_games_folder_add)) }
        }
      }, confirmButton = { Button(onClick = ::close) { Text(stringResource(R.string.migration_done)) } })
    return
  }

  val work = state.work
  val ready = work == null
  AlertDialog(onDismissRequest = ::close, title = { Text(stringResource(R.string.migration_title)) }, text = {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
      if (work != null) {
        Text(stringResource(work.label))
        val fraction = work.fraction
        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
      } else {
        Hint(stringResource(R.string.migration_sources))
        state.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (state.error == R.string.migration_recovery_failed) {
          TextButton(onClick = model::open) { Text(stringResource(R.string.migration_retry)) }
        }
        Button(onClick = { zipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) {
          Text(stringResource(R.string.migration_pick_zip))
        }
        state.archive?.let { archive ->
          val preview = archive.preview
          val type = if (archive.prepared.info.kind == "backup") R.string.migration_zip_disk else R.string.migration_zip_saves
          Text(archive.name.ifBlank { stringResource(type) }, style = MaterialTheme.typography.titleSmall)
          Text(stringResource(R.string.migration_zip_summary, stringResource(type), archive.prepared.files))
          if (preview.merge.moves.isNotEmpty() || preview.merge.conflicts.isNotEmpty() || preview.replace.isNotEmpty()) {
            Column(Modifier.selectableGroup()) {
              if (preview.merge.moves.isNotEmpty() || preview.merge.conflicts.isNotEmpty()) {
                DiskChoice(stringResource(R.string.migration_disk_merge), state.disk, DiskMode.MERGE, model::disk)
              }
              if (preview.replace.isNotEmpty()) {
                DiskChoice(stringResource(if (preview.existingDisk) R.string.migration_disk_replace else R.string.migration_disk_restore),
                  state.disk, DiskMode.REPLACE, model::disk)
              }
              DiskChoice(stringResource(R.string.migration_disk_skip), state.disk, DiskMode.SKIP, model::disk)
            }
            if (state.disk == DiskMode.REPLACE && preview.existingDisk) {
              Text(stringResource(R.string.migration_disk_warning), color = MaterialTheme.colorScheme.error)
            } else if (state.disk == DiskMode.MERGE) {
              Hint(stringResource(R.string.migration_merge_summary, preview.merge.imports, preview.merge.conflicts.size))
            }
          }
          if (preview.slots.isNotEmpty()) {
            MigrationToggle(stringResource(R.string.migration_include_slots, preview.imports, preview.slots.size - preview.imports),
              state.importSlots, model::slots)
            if (state.importSlots) for (slot in preview.slots.filter { it.from != it.to }.take(12)) {
              val from = migrationSlotLabel(slot.from)
              val to = slot.to
              Hint(when {
                to != null -> stringResource(R.string.migration_slot_moved, slot.game, from, migrationSlotLabel(to))
                slot.alreadyPresent -> stringResource(R.string.migration_slot_exists, slot.game, from)
                else -> stringResource(R.string.migration_slot_skipped, slot.game, from)
              })
            }
          }
          if (preview.unsupported > 0) Hint(stringResource(R.string.migration_slots_unidentified, preview.unsupported))
          TextButton(onClick = model::removeArchive) { Text(stringResource(R.string.migration_clear_zip)) }
        }
        Button(onClick = { jsonPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
          Text(stringResource(R.string.migration_pick_json))
        }
        state.settings?.let { settings ->
          Text(settings.name.ifBlank { stringResource(R.string.migration_pick_json) }, style = MaterialTheme.typography.titleSmall)
          Hint(stringResource(R.string.migration_settings_summary, settings.snapshot.gameCount, settings.conflicts))
          TextButton(onClick = model::removeSettings) { Text(stringResource(R.string.migration_clear_json)) }
        }
        if (state.canApply) {
          MigrationToggle(stringResource(R.string.migration_backup_first), state.backup, model::backup)
          if (state.backup) Hint(stringResource(R.string.migration_backup_help))
        }
      }
    }
  }, confirmButton = {
    Button(enabled = ready && state.canApply && state.error != R.string.migration_recovery_failed,
      onClick = { if (state.backup) safetyPicker.launch(null) else model.apply(null) }) {
      Text(stringResource(if (state.backup && state.canApply) R.string.migration_choose_backup else R.string.migration_apply))
    }
  }, dismissButton = {
    TextButton(enabled = ready, onClick = ::close) { Text(stringResource(android.R.string.cancel)) }
  })
}

@Composable
private fun migrationSlotLabel(slot: Int): String = when (slot) {
  SaveStateStore.AUTO_SLOT -> stringResource(R.string.exp_auto_slot)
  SaveStateStore.QUICK_SLOT -> stringResource(R.string.exp_quick_slot)
  else -> stringResource(R.string.state_slot, slot)
}

@Composable
private fun DiskChoice(label: String, selected: DiskMode, option: DiskMode, change: (DiskMode) -> Unit) {
  Row(Modifier.fillMaxWidth().selectable(selected == option, role = Role.RadioButton, onClick = { change(option) }).padding(8.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    RadioButton(selected == option, onClick = null)
    Text(label)
  }
}

@Composable
private fun MigrationToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
  Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = change).padding(8.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Checkbox(checked, onCheckedChange = null)
    Text(label)
  }
}
