package com.rfandango.haku_x.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.SlangPresets
import com.rfandango.haku_x.ui.common.ChoiceDialog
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
  var error by remember { mutableStateOf<String?>(null) }
  var choosing by remember { mutableStateOf<List<SlangPresets.Preset>?>(null) }
  val selected = remember(gameKey, revision) { store.slangPreset(gameKey) }
  val own = remember(gameKey, revision) { store.ownSlangPreset(gameKey) }
  val installed = remember(revision) { library.installed() }
  fun select(id: String?) {
    try {
      store.setSlangPreset(gameKey, id)
      error = null
      revision++
    } catch (e: Exception) {
      error = context.getString(R.string.slang_import_error, e.localizedMessage.orEmpty())
    }
  }
  fun importPreset(uri: Uri?, folder: Boolean) {
    if (uri == null) return
    scope.launch {
      busy = true
      error = null
      try {
        val imported = withContext(Dispatchers.IO) {
          if (folder) library.importFolder(context, uri)
          else {
            val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot open ZIP")
            input.use(library::importZip)
          }
        }
        if (imported.size == 1) select(imported.single().id)
        else choosing = imported
        revision++
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = context.getString(R.string.slang_import_error, e.localizedMessage.orEmpty())
      } finally {
        busy = false
      }
    }
  }
  val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importPreset(it, false) }
  val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { importPreset(it, true) }
  val label = installed.firstOrNull { it.id == selected }?.label
    ?: stringResource(if (selected == null || selected == SlangPresets.BUILTIN) R.string.slang_builtin else R.string.slang_missing)
  ListItem(headlineContent = { Text(stringResource(R.string.slang_title)) },
    supportingContent = { Text(label) }, modifier = Modifier.clickable(enabled = !busy) { choosing = installed })
  TextButton(onClick = { pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
    enabled = !busy) { Text(stringResource(R.string.slang_import_zip)) }
  TextButton(onClick = { pickFolder.launch(null) }, enabled = !busy) { Text(stringResource(R.string.slang_import_folder)) }
  if (busy) Hint(stringResource(R.string.slang_importing))
  error?.let { Hint(it) }
  choosing?.let { presets ->
    val inherit = if (gameKey == null) emptyList() else listOf(null to stringResource(R.string.extra_picture_use_global_value))
    val values = inherit + listOf(SlangPresets.BUILTIN to stringResource(R.string.slang_builtin)) +
      presets.map { it.id to it.label }
    ChoiceDialog(title = stringResource(R.string.slang_title), options = values,
      current = own ?: if (gameKey == null) SlangPresets.BUILTIN else null,
      onPick = { select(it); choosing = null }, onDismiss = { choosing = null })
  }
}
