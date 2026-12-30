package com.rfandango.haku_x.ui.settings

import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.rfandango.haku_x.ui.common.SwitchItem
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.*
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.PlayOptions

@Composable internal fun PlayOptionsSection() {
  val context=LocalContext.current
  var refresh by remember { mutableIntStateOf(0) }
  val archives=remember(refresh) { context.filesDir.listFiles().orEmpty().filter {
    it.isFile && it.name.startsWith("before-update-") && it.extension=="zip"
  }.sortedByDescending { it.lastModified() } }
  var last by remember { mutableStateOf<java.io.File?>(null) }
  val scope=rememberCoroutineScope()
  val export=androidx.activity.compose.rememberLauncherForActivityResult(
    androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")
  ) { uri ->
    val file=last
    if(uri!=null && file!=null) scope.launch {
      val ok=withContext(Dispatchers.IO) { runCatching {
        context.contentResolver.openOutputStream(uri,"wt")!!.use { out -> file.inputStream().use { it.copyTo(out) } }
      }.isSuccess }
      if(!ok) android.widget.Toast.makeText(context,R.string.extra_save_failed,android.widget.Toast.LENGTH_LONG).show()
    }
  }
  Text(stringResource(R.string.free327,context.filesDir.usableSpace/1048576),style=MaterialTheme.typography.bodySmall)
  for(file in archives) {
    TextButton(onClick={last=file;export.launch(file.name)}) {
      Text(stringResource(R.string.export327)+" · "+file.name+" · "+android.text.format.Formatter.formatShortFileSize(context,file.length()))
    }
    TextButton(onClick={
      android.app.AlertDialog.Builder(context).setMessage(R.string.delete327)
        .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok) { _,_ ->
          if(file.delete()) refresh++ else android.widget.Toast.makeText(context,R.string.extra_save_failed,1).show()
        }.show()
    }) { Text(stringResource(R.string.state_delete)) }
  }
  val options=remember { PlayOptions(context) }
  fun persist(key:String,value:Int):Boolean = options.put(key,value).also {
    if(!it) android.widget.Toast.makeText(context,R.string.extra_save_failed,1).show()
  }
  val orientations=context.resources.getStringArray(R.array.game_orientation)
  var orientation by remember { mutableIntStateOf(options.get("orientation")) }
  TextButton(onClick={
    val next=(orientation+1)%orientations.size
    if(persist("orientation",next)) orientation=next
  }) { Text(stringResource(R.string.orientation_label)+" · "+orientations[orientation]) }
  var interval by remember { mutableIntStateOf(options.get("minutes")) }
  IntSettingSlider(stringResource(R.string.periodic),interval,0..30,{if(it==0) "—" else "$it"},step=5) {
    if(persist("minutes",it)) interval=it
  }
  for((key,label) in listOf("versions" to R.string.keep_versions,"undo" to R.string.undo_load,
      "vibrate" to R.string.quick_vibration,"backup" to R.string.pre_update)) {
    var enabled by remember(key) { mutableStateOf(options.get(key,if(key=="backup") 1 else 0)==1) }
    SwitchItem(stringResource(label),null,enabled) { if(persist(key,if(it) 1 else 0)) enabled=it }
  }
}
