package com.rfandango.haku_x.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.TranslationProvider
import com.rfandango.haku_x.GoogleModels
import com.rfandango.haku_x.GameLanguage
import com.rfandango.haku_x.ModelStatus
import com.rfandango.haku_x.OpusRoutes
import com.rfandango.haku_x.R
import com.rfandango.haku_x.TranslationModels
import kotlinx.coroutines.delay

@Composable
internal fun scanIntervalLabel(index: Int) = stringArrayResource(R.array.bf_subtitle_intervals)[index]

@Composable
internal fun TranslationModelRow(language:Int,target:Int,provider:TranslationProvider) = key(language,target,provider) {
  when (provider) {
    TranslationProvider.OPUS -> OpusModelRow(language,target)
    TranslationProvider.GOOGLE -> GoogleModelRow(GameLanguage.source(language),OpusRoutes.targets[target])
    TranslationProvider.SAVED -> Unit
  }
}

@Composable
private fun GoogleModelRow(source: String, target: String) {
  val context = LocalContext.current
  val title = stringResource(R.string.bf_model_title)
  val loader = remember(context, source, target) { GoogleModels(context,source,target) }
  val focus = remember { FocusRequester() }
  var confirm by remember { mutableStateOf(false) }
  var status by remember { mutableStateOf(ModelStatus.CHECKING) }
  fun refresh(approved: Boolean) = loader.check(approved) { status = it }
  DisposableEffect(loader) {
    refresh(false)
    onDispose { loader.close() }
  }
  val action: () -> Unit = {
    if (!status.busy) {
      if (status == ModelStatus.READY) refresh(false) else confirm = true
    }
  }
  SettingsTarget(R.string.bf_model_title,focus) {
    ListItem(
      headlineContent = { Text("$title · Google Translate") },
      supportingContent = {
        Text(if (source == target) stringResource(R.string.tr_same)
             else "${source.uppercase()} → ${target.uppercase()} · " + stringResource(status.label))
      },
      trailingContent = {
        if (status.busy) CircularProgressIndicator()
        else Text(stringResource(status.action), color = MaterialTheme.colorScheme.primary)
      },
      modifier = Modifier.settingsActionFocus(focus,action).clickable(enabled = !status.busy,onClick = action))
  }
  if (confirm) AlertDialog(
    onDismissRequest = { confirm = false },
    title = { Text("Google Translate") },
    text = { Text(loader.confirmation) },
    confirmButton = { TextButton(onClick = { confirm = false; refresh(true) }) {
      Text(stringResource(R.string.bf_model_download))
    }},
    dismissButton = { TextButton(onClick = { confirm = false }) {
      Text(stringResource(android.R.string.cancel))
    }}
  )
}

@Composable
private fun OpusModelRow(language:Int,target:Int) {
  val context=LocalContext.current
  val loader=remember(context) { TranslationModels(context,GameLanguage.source(language),OpusRoutes.targets[target]) }
  var status by remember { mutableStateOf(ModelStatus.CHECKING) }
  var confirm by remember { mutableStateOf(false) }
  var license by remember { mutableStateOf(false) }
  var received by remember { mutableLongStateOf(0) }
  val focus=remember { FocusRequester() }
  fun refresh(approved:Boolean=false,uri:android.net.Uri?=null) = loader.check(approved,uri) { status=it }
  DisposableEffect(loader) {
    refresh()
    onDispose { loader.close() }
  }
  val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if(uri!=null) refresh(true,uri)
  }
  LaunchedEffect(status) {
    while(status==ModelStatus.DOWNLOADING) {
      received=loader.downloaded
      delay(400)
    }
  }
  val action:()->Unit={
    when {
      status==ModelStatus.READY -> license=true
      !status.busy -> confirm=true
    }
  }
  val down=status==ModelStatus.DOWNLOADING
  val title=stringResource(R.string.bf_model_title)
  val total=OpusRoutes.estimate(loader.total)
  SettingsTarget(R.string.bf_model_title,focus) {
    ListItem(
      headlineContent={ Text(title+" · OPUS-MT") },
      supportingContent={ Text(when {
        loader.total==0L -> stringResource(R.string.tr_same)
        down -> loader.description+" · "+stringResource(R.string.tr_progress,received/1048576,total)
        else -> loader.description+" · "+stringResource(R.string.tr_size,total)+" · "+stringResource(status.label)
      }) },
      trailingContent={
        if(status.busy) CircularProgressIndicator()
        else Text(stringResource(if(status==ModelStatus.READY) R.string.tr_about else R.string.bf_model_download),
          color=MaterialTheme.colorScheme.primary)
      },
      modifier=Modifier.settingsActionFocus(focus,action).clickable(enabled=!status.busy,onClick=action))
  }
  if(down) {
    LinearProgressIndicator(progress={ (received.toFloat()/loader.total).coerceIn(0f,1f) },
      modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp))
    TextButton(onClick={ loader.close();refresh() }) { Text(stringResource(android.R.string.cancel)) }
  } else if(!status.busy && status!=ModelStatus.READY) {
    TextButton(onClick={ picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream")) }) {
      Text(stringResource(R.string.tr_import_opus))
    }
  }
  if(confirm || license) {
    val notice=remember { context.assets.open("opus/NOTICE.txt").bufferedReader().use { it.readText() } }
    fun close() { confirm=false;license=false }
    AlertDialog(onDismissRequest={ close() },title={Text("OPUS-MT · "+loader.description)},
      text={Column(Modifier.verticalScroll(rememberScrollState())) {
        if(confirm) {
          Text(loader.confirmation)
          Spacer(Modifier.height(12.dp))
        }
        if(loader.via) Text(stringResource(R.string.tr_pivot))
        Text(loader.packs.joinToString("\n") { it.id+" · "+OpusRoutes.estimate(it.bytes)+" MiB" })
        Text(notice,style=MaterialTheme.typography.bodySmall)
      }},
      confirmButton={ TextButton(onClick={ if(confirm) refresh(true);close() }) {
        Text(stringResource(if(confirm) R.string.bf_model_download else android.R.string.ok))
      }},
      dismissButton={ if(confirm) TextButton(onClick={ close() }) { Text(stringResource(android.R.string.cancel)) } })
  }
}
