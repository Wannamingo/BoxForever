package com.rfandango.haku_x.ui.settings

import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.rfandango.haku_x.data.DriveSignInRequired
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.ThumbnailShape
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Pick(val action: CloudSaves.Choice, val item: CloudSaves.CatalogItem? = null)

@Composable
internal fun CloudSaveCatalogDialog(onDismiss: () -> Unit, gameKey: String? = null) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var refresh by remember { mutableIntStateOf(0) }
  var selected by remember(gameKey) { mutableStateOf(gameKey) }
  var confirmation by remember { mutableStateOf<Pick?>(null) }
  var working by remember { mutableStateOf(false) }
  var message by remember { mutableStateOf<String?>(null) }
  val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
  val listing by produceState<Result<CloudSaves.Catalog>?>(null, gameKey, refresh) {
    value = null
    value = withContext(Dispatchers.IO) { runCatching { CloudSaves.catalog(context, gameKey) } }
  }
  val catalog = listing?.getOrNull()
  val entry = catalog?.entries?.firstOrNull { it.key == selected }
  fun apply(pick: Pick) {
    if (catalog == null || entry == null || working) return
    confirmation = null
    working = true
    message = null
    scope.launch {
      try {
        val result = withContext(Dispatchers.IO) { CloudSaves.choose(context, catalog, entry, pick.action, pick.item) }
        message = when (result.decision) {
          CloudSaves.Decision.APPLIED -> context.getString(R.string.cloud_versions_applied,
            SaveStateStore.label(context, checkNotNull(result.slot)))
          CloudSaves.Decision.BUSY -> context.getString(R.string.cloud_versions_busy)
          CloudSaves.Decision.CHANGED -> context.getString(R.string.cloud_versions_changed)
          CloudSaves.Decision.PROTECTED -> context.getString(R.string.cloud_versions_protected)
          CloudSaves.Decision.NO_FREE_SLOT -> context.getString(R.string.cloud_versions_no_slot)
        }
      } catch (cancelled: CancellationException) { throw cancelled }
      catch (error: Exception) {
        Log.w("hakuX-cloud-saves", "Cloud version action failed", error)
        message = context.getString(if (error is DriveSignInRequired) R.string.state_cloud_sign_in_again else R.string.cloud_versions_failed)
      } finally {
        working = false
        refresh++
      }
    }
  }

  // Keep the comparison dialog mounted under confirmation so that the previews and scroll position stay put.
  AlertDialog(onDismissRequest = { if (!working && confirmation == null) onDismiss() },
    title = { Text(entry?.title ?: stringResource(R.string.cloud_versions_title)) }, text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        when {
          working || listing == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
          catalog == null -> Text(stringResource(if (listing?.exceptionOrNull() is DriveSignInRequired)
            R.string.state_cloud_sign_in_again else R.string.state_cloud_unavailable))
          entry != null -> LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (entry.conflict) item { Text(stringResource(R.string.cloud_versions_conflict), color = MaterialTheme.colorScheme.error) }
            item { Text(stringResource(R.string.cloud_versions_local), style = MaterialTheme.typography.titleSmall) }
            item {
              val local = entry.local
              if (local == null) Text(stringResource(R.string.cloud_versions_local_empty))
              else {
                val image by produceState<ImageBitmap?>(null, catalog, entry) {
                  value = withContext(Dispatchers.IO) { runCatching { decode(catalog.localPreview(context, entry)) }.getOrNull() }
                }
                VersionRow(image, date.format(Date(local.version.time)), local.device,
                  if (local.protected) stringResource(R.string.cloud_versions_protected) else null)
                if (entry.active != local.version.sha || entry.conflict) {
                  TextButton(onClick = { confirmation = Pick(CloudSaves.Choice.LOCAL) }) {
                    Text(stringResource(R.string.cloud_versions_use_local))
                  }
                }
              }
            }
            item { HorizontalDivider(); Text(stringResource(R.string.cloud_versions_remote), style = MaterialTheme.typography.titleSmall) }
            if (entry.copies.isEmpty()) item { Text(stringResource(R.string.state_cloud_catalog_empty)) }
            items(entry.copies, key = { it.archiveName }) { item ->
              CloudVersionRow(catalog, entry, item, date.format(Date(item.savedAt)),
                select = { confirmation = Pick(CloudSaves.Choice.CLOUD, item) },
                restore = { apply(Pick(CloudSaves.Choice.FREE_SLOT, item)) })
            }
          }
          catalog.entries.isEmpty() -> Text(stringResource(R.string.state_cloud_catalog_empty))
          else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(catalog.entries, key = { it.key }) { game ->
              TextButton(onClick = { selected = game.key; message = null }) {
                Column(Modifier.fillMaxWidth()) {
                  Text(game.title, style = MaterialTheme.typography.titleSmall)
                  Text(game.key, style = MaterialTheme.typography.bodySmall)
                  if (game.conflict) Text(stringResource(R.string.cloud_versions_conflict), color = MaterialTheme.colorScheme.error)
                }
              }
            }
          }
        }
      }
    }, confirmButton = {
      TextButton(enabled = !working && listing != null, onClick = { refresh++ }) {
        Text(stringResource(R.string.state_cloud_catalog_refresh))
      }
    }, dismissButton = {
      TextButton(enabled = !working, onClick = {
        if (selected != null && gameKey == null) { selected = null; message = null } else onDismiss()
      }) { Text(stringResource(if (selected != null && gameKey == null) R.string.cloud_versions_back else android.R.string.cancel)) }
    })
  confirmation?.let { pending ->
    ConfirmDialog(stringResource(if (pending.action == CloudSaves.Choice.LOCAL) R.string.cloud_versions_use_local
      else R.string.cloud_versions_use_cloud), stringResource(R.string.cloud_versions_confirm),
      stringResource(R.string.cloud_versions_confirm_action), onConfirm = { apply(pending) }, onDismiss = { confirmation = null })
  }
}

@Composable
private fun CloudVersionRow(catalog: CloudSaves.Catalog, entry: CloudSaves.GameVersions, item: CloudSaves.CatalogItem,
  date: String, select: () -> Unit, restore: () -> Unit) {
  val context = LocalContext.current
  val device by produceState<String?>(null, catalog, item) {
    value = withContext(Dispatchers.IO) { runCatching { catalog.device(context, item) }.getOrNull() }
  }
  val image by produceState<ImageBitmap?>(null, catalog, item) {
    value = withContext(Dispatchers.IO) { runCatching { decode(catalog.preview(context, item)) }.getOrNull() }
  }
  val status = when {
    !item.ready -> stringResource(R.string.state_cloud_catalog_unconfirmed)
    item.sha == entry.active -> stringResource(R.string.cloud_versions_current)
    item.sha == entry.local?.version?.sha -> stringResource(R.string.cloud_versions_same)
    else -> null
  }
  Column {
    VersionRow(image, date, device ?: stringResource(R.string.cloud_versions_device_unknown), status)
    if (item.ready) {
      val local = entry.local
      if ((local?.protected != true || item.sha == local.version.sha) &&
        (entry.conflict || item.sha != local?.version?.sha)) {
        TextButton(onClick = select) { Text(stringResource(R.string.cloud_versions_use_cloud)) }
      }
      TextButton(onClick = restore) { Text(stringResource(R.string.cloud_versions_restore_free)) }
    }
  }
}

@Composable
private fun VersionRow(image: ImageBitmap?, date: String, device: String, status: String?) {
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    val size = Modifier.size(76.dp, 56.dp).clip(ThumbnailShape)
    if (image != null) Image(image, null, size, contentScale = ContentScale.Crop)
    else Box(size.background(MaterialTheme.colorScheme.surfaceVariant))
    Column(Modifier.weight(1f)) {
      Text(date, style = MaterialTheme.typography.bodyMedium)
      Text(device, style = MaterialTheme.typography.bodySmall)
      status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
  }
}

private fun decode(data: ByteArray?): ImageBitmap? {
  data ?: return null
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
  if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
  val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 256).coerceAtLeast(1))
  return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}
