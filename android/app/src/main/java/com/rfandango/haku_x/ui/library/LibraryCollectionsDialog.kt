package com.rfandango.haku_x.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.LibraryOrganization
import com.rfandango.haku_x.ui.common.ConfirmDialog

@Composable
internal fun LibraryCollectionsDialog(organization: LibraryOrganization, onDismiss: () -> Unit,
  gameKey: String? = null, onPick: ((String) -> Unit)? = null) {
  val state by organization.state.collectAsStateWithLifecycle()
  var editor by remember { mutableStateOf(false) }
  var editing by remember { mutableStateOf<LibraryOrganization.Collection?>(null) }
  var deleting by remember { mutableStateOf<LibraryOrganization.Collection?>(null) }
  if (editor) {
    val collection = editing
    var name by remember(collection) { mutableStateOf(collection?.name.orEmpty()) }
    AlertDialog(onDismissRequest = { editor = false },
      title = { Text(stringResource(if (collection == null) R.string.library_collection_create else R.string.library_collection_rename)) },
      text = { OutlinedTextField(name, { name = it.take(60) }, label = { Text(stringResource(R.string.library_collection_name)) },
        singleLine = true) },
      confirmButton = { TextButton(enabled = state.nameAvailable(name, collection?.id), onClick = {
        if (collection == null) organization.create(name, gameKey)?.let { onPick?.invoke(it) }
        else organization.rename(collection.id, name)
        editor = false
      }) { Text(stringResource(R.string.library_collection_save)) } },
      dismissButton = { TextButton(onClick = { editor = false }) { Text(stringResource(android.R.string.cancel)) } })
    return
  }
  deleting?.let { collection ->
    ConfirmDialog(stringResource(R.string.library_collection_delete),
      stringResource(R.string.library_collection_delete_message, collection.name), stringResource(R.string.library_collection_delete),
      onConfirm = { organization.delete(collection.id); deleting = null }, onDismiss = { deleting = null })
    return
  }
  AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.library_collections)) }, text = {
    if (state.collections.isEmpty()) Text(stringResource(R.string.library_collection_empty))
    else LazyColumn(Modifier.heightIn(max = 300.dp)) {
      items(state.collections, key = { it.id }) { collection ->
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (gameKey != null) {
            val checked = gameKey in collection.titles
            Row(Modifier.weight(1f).toggleable(checked, role = Role.Checkbox) {
              organization.toggleMembership(collection.id, gameKey)
            }, verticalAlignment = Alignment.CenterVertically) {
              Checkbox(checked, null)
              Text(collection.name)
            }
          } else {
            Column(Modifier.weight(1f).clickable { onPick?.invoke(collection.id) }) {
              Text(collection.name, style = MaterialTheme.typography.titleSmall)
              Text(stringResource(R.string.library_collection_count, collection.titles.size), style = MaterialTheme.typography.bodySmall)
            }
          }
          IconButton(onClick = { editing = collection; editor = true }) {
            Icon(Icons.Filled.Edit, stringResource(R.string.library_collection_rename))
          }
          IconButton(onClick = { deleting = collection }) {
            Icon(Icons.Filled.Delete, stringResource(R.string.library_collection_delete))
          }
        }
      }
    }
  }, confirmButton = {
    TextButton(onClick = { editing = null; editor = true }) { Text(stringResource(R.string.library_collection_create)) }
  }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.library_collection_done)) } })
}
