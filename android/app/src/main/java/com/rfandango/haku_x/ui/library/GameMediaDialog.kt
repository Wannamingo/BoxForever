package com.rfandango.haku_x.ui.library

import android.content.ClipData
import android.content.Intent
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.GameMediaStore
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GameMediaDialog(game: String, onClose: () -> Unit) {
  val context = LocalContext.current
  val resolver = context.contentResolver
  var revision by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) { revision++; onPauseOrDispose {} }
  DisposableEffect(resolver) {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean, uri: Uri?) { revision++ }
    }
    if (Build.VERSION.SDK_INT >= 29) {
      resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
      resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
    }
    onDispose { if (Build.VERSION.SDK_INT >= 29) resolver.unregisterContentObserver(observer) }
  }
  val media by produceState<List<GameMediaStore.Item>?>(null, game, revision) {
    value = withContext(Dispatchers.IO) {
      runCatching { GameMediaStore(context).use { it.items(game) } }.getOrDefault(emptyList())
    }
  }
  fun open(item: GameMediaStore.Item, share: Boolean) {
    val intent = Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
      if (share) {
        type = item.mime
        putExtra(Intent.EXTRA_STREAM, item.uri)
      } else setDataAndType(item.uri, item.mime)
      clipData = ClipData.newRawUri("BoxForever", item.uri)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(if (share) Intent.createChooser(intent, null) else intent) }
      .onFailure {
        Toast.makeText(context, R.string.ux_media_unavailable, Toast.LENGTH_SHORT).show()
        revision++
      }
  }
  AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.ux_media)) },
    text = {
      val entries = media
      when {
        entries == null -> CircularProgressIndicator()
        entries.isEmpty() -> Text(stringResource(R.string.ux_media_empty))
        else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
          items(entries, key = { it.uri.toString() }) { item ->
            val thumbnail by produceState<ImageBitmap?>(null, item.uri) {
              value = withContext(Dispatchers.IO) {
                runCatching {
                  val bitmap = if (Build.VERSION.SDK_INT >= 29) resolver.loadThumbnail(item.uri, Size(240, 160), null)
                  else resolver.openInputStream(item.uri)?.use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
                  }
                  bitmap?.asImageBitmap()
                }.getOrNull()
              }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
              thumbnail?.let { Image(it, null, Modifier.size(88.dp, 64.dp), contentScale = ContentScale.Crop) }
              Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(stringResource(if (item.mime.startsWith("video/")) R.string.ux_media_clip else R.string.ux_media_screen))
                Text(DateFormat.getDateTimeInstance().format(Date(item.created)), style = MaterialTheme.typography.bodySmall)
                Row {
                  TextButton(onClick = { open(item, false) }) { Text(stringResource(R.string.ux_media_open)) }
                  TextButton(onClick = { open(item, true) }) { Text(stringResource(R.string.ux_media_share)) }
                }
              }
            }
          }
        }
      }
    }, confirmButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.ok)) } })
}
