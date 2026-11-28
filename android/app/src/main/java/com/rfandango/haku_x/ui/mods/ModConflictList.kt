package com.rfandango.haku_x.ui.mods

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.ModFileConflict
import com.rfandango.haku_x.data.ModInfo
import com.rfandango.haku_x.ui.common.ActionItem
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.EmptyText
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.SubScreen

@Composable
internal fun ModConflictList(
  gameTitle: String,
  conflicts: List<ModFileConflict>,
  snackbar: SnackbarHostState,
  onBack: () -> Unit,
  onChoose: (path: String, modId: String?) -> Unit,
) {
  var picking by rememberSaveable { mutableStateOf<String?>(null) }
  SubScreen(stringResource(R.string.mods_conflicts_title), subtitle = gameTitle, onBack = onBack, snackbar = snackbar) { padding ->
    LazyColumn(Modifier.padding(padding).fillMaxSize()) {
      if (conflicts.isEmpty()) {
        item { EmptyText(stringResource(R.string.mods_conflicts_none)) }
      } else {
        item { Hint(stringResource(R.string.mods_conflicts_restart)) }
        items(conflicts, key = { it.key }) { conflict ->
          val sources = conflict.providers.joinToString { conflict.label(it) }
          val active = stringResource(R.string.mods_conflicts_active, conflict.label(conflict.active))
          ActionItem(conflict.path, "$sources\n$active", null) { picking = conflict.key }
        }
      }
    }
  }
  conflicts.find { it.key == picking }?.let { conflict ->
    val automatic = stringResource(R.string.mods_conflicts_auto, conflict.label(conflict.automatic))
    val options = listOf<Pair<String?, String>>(null to automatic) +
      conflict.providers.map { it.id to conflict.label(it) }
    ChoiceDialog(conflict.path, options, conflict.preferred, onPick = { id ->
      picking = null
      onChoose(conflict.key, id)
    }, onDismiss = { picking = null })
  }
}

private fun ModFileConflict.label(mod: ModInfo): String =
  if (providers.any { it.id != mod.id && it.name == mod.name }) "${mod.name} (${mod.id})" else mod.name
