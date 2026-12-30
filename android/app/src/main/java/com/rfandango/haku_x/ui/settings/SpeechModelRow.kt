package com.rfandango.haku_x.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.SpeechFiles
import com.rfandango.haku_x.R
import kotlinx.coroutines.*

@Composable
internal fun SpeechModelRow() {
  val context=LocalContext.current
  val scope=rememberCoroutineScope()
  var loading by remember { mutableStateOf(false) }
  var installed by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  var show by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { installed=withContext(Dispatchers.IO) { SpeechFiles.valid(context) } }
  fun install(from:List<android.net.Uri>?=null) {
    if(loading) return
    loading=true
    failed=false
    scope.launch {
      try {
        withTimeout(150000) { SpeechFiles.install(context,from) }
        installed=true
      } catch(e:Exception) {
        failed=true
      } finally { loading=false }
    }
  }
  val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
    if(it.isNotEmpty()) install(it)
  }
  ListItem(headlineContent={ Text(stringResource(if(installed) R.string.tr_speech_ready else R.string.tr_en)) },
    supportingContent={ Text(stringResource(when {failed->R.string.tr_install_error; loading->R.string.bf_downloading; else->R.string.tr_license})) })
  if(!installed && !loading) {
    TextButton(onClick={show=true}) { Text(stringResource(R.string.tr_download)) }
    TextButton(onClick={picker.launch(arrayOf("*/*"))}) { Text(stringResource(R.string.tr_import_voice)) }
  }
  if(show) AlertDialog(onDismissRequest={show=false},title={Text("tinyasr")},
    text={Text(stringResource(R.string.tr_consent))},
    confirmButton={TextButton(onClick={show=false;install()}) { Text(stringResource(R.string.bf_model_download)) }},
    dismissButton={TextButton(onClick={show=false}) { Text(stringResource(android.R.string.cancel)) }})
}
