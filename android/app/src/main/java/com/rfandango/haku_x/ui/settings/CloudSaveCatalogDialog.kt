package com.rfandango.haku_x.ui.settings

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.CloudSaves
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.ui.common.ThumbnailShape
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CloudSaveCatalogDialog(onDismiss: () -> Unit) {
  val context = LocalContext.current
  var refresh by remember { mutableIntStateOf(0) }
  val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
  val listing by produceState<Result<CloudSaves.Catalog>?>(null, refresh) {
    value = null
    value = withContext(Dispatchers.IO) { runCatching { CloudSaves.catalog(context) } }
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.state_cloud_catalog)) },
    text = {
      val catalog = listing?.getOrNull()
      when {
        listing == null -> LinearProgressIndicator()
        catalog == null -> Text(stringResource(R.string.state_cloud_unavailable))
        catalog.entries.isEmpty() -> Text(stringResource(R.string.state_cloud_catalog_empty))
        else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
          items(catalog.entries, key = { it.archiveName }) { item ->
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
              CloudFrame(catalog, item)
              Column(Modifier.padding(start = 12.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall)
                Text(SaveStateStore.label(context, item.slot) + " · " + dateFormat.format(Date(item.savedAt)),
                  style = MaterialTheme.typography.bodySmall)
                Text(item.key, style = MaterialTheme.typography.bodySmall)
                if (!item.ready) Text(stringResource(R.string.state_cloud_catalog_unconfirmed),
                  color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(enabled = listing != null, onClick = { refresh++ }) { Text(stringResource(R.string.state_cloud_catalog_refresh)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
  )
}

@Composable
private fun CloudFrame(catalog: CloudSaves.Catalog, item: CloudSaves.CatalogItem) {
  val context = LocalContext.current
  val frame by produceState<ImageBitmap?>(null, catalog, item) {
    value = withContext(Dispatchers.IO) {
      runCatching {
        catalog.preview(context, item)?.let { data ->
          val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
          BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
          if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return@let null
          val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 256).coerceAtLeast(1))
          BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap()
        }
      }.getOrNull()
    }
  }
  val size = Modifier.size(96.dp, 64.dp).clip(ThumbnailShape)
  val bitmap = frame
  if (bitmap != null) Image(bitmap, null, size, contentScale = ContentScale.Crop)
  else Box(size.background(MaterialTheme.colorScheme.surfaceVariant))
}
