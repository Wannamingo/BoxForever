package com.rfandango.haku_x.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.TranslationProvider
import com.rfandango.haku_x.R
import com.rfandango.haku_x.CaptionBook
import com.rfandango.haku_x.Crop
import com.rfandango.haku_x.PhraseList
import com.rfandango.haku_x.GameLanguage
import com.rfandango.haku_x.data.ExperienceSetting as S
import com.rfandango.haku_x.data.ExperienceOptions
import kotlinx.coroutines.*

internal val captionChoices=mapOf(
  S.TEXT_TARGET to listOf(R.string.tr_russian,R.string.bf_en,R.string.bf_es,R.string.bf_de,R.string.bf_pt,R.string.bf_fr,R.string.bf_it),
  S.TEXT_SOURCE to listOf(R.string.tr_screen,R.string.tr_audio,R.string.tr_hybrid),
  S.TEXT_ENGINE to listOf(R.string.tr_engine_local,R.string.tr_engine_dictionary,R.string.tr_engine_google),
  S.TEXT_COLOR to listOf(R.string.tr_white,R.string.tr_gold,R.string.tr_mint),
  S.TEXT_POS to listOf(R.string.tr_raised,R.string.bf_subtitle_bottom,R.string.bf_subtitle_center,R.string.bf_subtitle_top)
)

@Composable
internal fun AreaPicker(o:ExperienceOptions,save:(Crop?)->Unit) {
  val color=MaterialTheme.colorScheme.primary
  var rect by remember(o) { mutableStateOf(Crop.custom(o)) }
  val commit by rememberUpdatedState(save)
  Column(Modifier.padding(16.dp)) {
    Text(stringResource(R.string.tr_area))
    Canvas(Modifier.padding(top=10.dp).fillMaxWidth().height(170.dp)
      .background(MaterialTheme.colorScheme.surfaceVariant)
      .pointerInput(o) {
        var start=Offset.Zero
        detectDragGestures(onDragStart={ start=it },onDragEnd={ commit(rect) },onDragCancel={rect=Crop.custom(o)}) { change,_ ->
          change.consume()
          fun x(p:Offset)=(100*p.x/size.width).toInt().coerceIn(0,100)
          fun y(p:Offset)=(100*p.y/size.height).toInt().coerceIn(0,100)
          val end=change.position
          val left=minOf(x(start),x(end),85)
          val top=minOf(y(start),y(end),90)
          rect=Crop(left,top,maxOf(x(start),x(end),left+15),maxOf(y(start),y(end),top+10))
        }
      }) {
        val pos=Offset(size.width*rect.x/100,size.height*rect.y/100)
        val span=Size(size.width*(rect.right-rect.x)/100,size.height*(rect.bottom-rect.y)/100)
        drawRect(color.copy(alpha=.18f),pos,span)
        drawRect(color,pos,span,style=Stroke(2.dp.toPx()))
      }
    TextButton(onClick={save(null)}) { Text(stringResource(R.string.tr_reset)) }
  }
}

@Composable
internal fun DictionaryRow(game:String,language:Int,target:Int,provider:TranslationProvider,creditPercent:Int) = key(game,language,target,provider) {
  val ctx=LocalContext.current
  val book=remember { CaptionBook(ctx,game,GameLanguage.source(language),com.rfandango.haku_x.OpusRoutes.targets[target],provider) }
  var open by remember { mutableStateOf(false) }
  var message by remember { mutableIntStateOf(0) }
  var body by remember { mutableStateOf("") }
  var recent by remember { mutableStateOf(emptyMap<String,String>()) }
  val scope=rememberCoroutineScope()
  fun runIo(block: suspend ()->Unit) {
    scope.launch {
      try { block() } catch(e:Exception) {
        if(e is CancellationException) throw e
        message=R.string.tr_invalid
      }
    }
  }
  val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if(uri!=null) runIo {
      body=withContext(Dispatchers.IO) {
        val builder=StringBuilder()
        requireNotNull(ctx.contentResolver.openInputStream(uri)).bufferedReader().use { r ->
          val buf=CharArray(4096)
          while(true) {
            val n=r.read(buf)
            if(n<0) break
            require(builder.length+n<=65536)
            builder.append(buf,0,n)
          }
        }
        builder.toString().also { PhraseList.parse(it) }
      }
      message=0
    }
  }
  val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
    if(uri!=null) runIo {
      val value=body
      withContext(Dispatchers.IO) {
        PhraseList.parse(value)
        requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(value) }
      }
      message=R.string.tr_saved
    }
  }
  ListItem(headlineContent={ Text(stringResource(R.string.tr_dict)) },modifier=Modifier.clickable {
    runIo {
      val result=withContext(Dispatchers.IO) { book.dictionary() to book.entries(50) }
      body=result.first
      recent=result.second
      message=0
      open=true
    }
  })
  if(open) AlertDialog(onDismissRequest={open=false},title={Text(stringResource(R.string.tr_dict))},
    text={
      Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.tr_edit),style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(body,{body=it;message=0},minLines=3,maxLines=6,modifier=Modifier.fillMaxWidth())
        Row {
          TextButton(onClick={importer.launch(arrayOf("text/*"))}) {Text(stringResource(R.string.tr_import))}
          TextButton(onClick={export.launch("phrases.txt")}) {Text(stringResource(R.string.tr_export))}
        }
        if(message!=0) Text(stringResource(message),color=MaterialTheme.colorScheme.primary)
        TextButton(onClick={runIo {
          withContext(Dispatchers.IO) { book.clear() }
          recent=emptyMap()
          message=R.string.tr_saved
        }}) {Text(stringResource(R.string.tr_clear))}
        if(recent.isNotEmpty()) {
          Text(stringResource(R.string.tr_recent),style=MaterialTheme.typography.titleMedium)
          if (provider == TranslationProvider.GOOGLE) {
            androidx.compose.foundation.Image(
              painter = androidx.compose.ui.res.painterResource(
                if (androidx.compose.foundation.isSystemInDarkTheme()) R.drawable.bf_google_white else R.drawable.bf_google_greyscale
              ),
              contentDescription = stringResource(R.string.tr_google_credit),
              modifier = Modifier.width(176.dp).height(16.dp),
              alpha = com.rfandango.haku_x.creditOpacity(creditPercent)
            )
          }
          Text(stringResource(R.string.tr_translated))
          recent.forEach { (src,dst) ->
            ListItem(headlineContent={Text(src)},supportingContent={Text(dst)},modifier=Modifier.clickable {
              body=(body.trimEnd()+"\n!"+src.replace('\n',' ')+" = "+dst.replace('\n',' ')).trim()
            })
          }
        }
      }
    },confirmButton={TextButton(onClick={runIo {
      val text=body
      withContext(Dispatchers.IO) { book.save(text) }
      open=false
    }}) {Text(stringResource(R.string.tr_ok))}},
    dismissButton={TextButton(onClick={open=false}) {Text(stringResource(android.R.string.cancel))}})
}

/** Match the in-game badge size and panel color while the slider is dragged. */
@Composable
internal fun GoogleCreditPreview(percent: Int, panelPercent: Int) {
  Box(
    Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    contentAlignment = androidx.compose.ui.Alignment.Center
  ) {
    Box(
      Modifier.background(
        Color(0xff1a1e24).copy(alpha = panelPercent / 100f),
        androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
      ).padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
      androidx.compose.foundation.Image(
        painter = androidx.compose.ui.res.painterResource(R.drawable.bf_google_white),
        contentDescription = stringResource(R.string.tr_google_credit),
        modifier = Modifier.width(176.dp).height(16.dp),
        alpha = com.rfandango.haku_x.creditOpacity(percent)
      )
    }
  }
}
