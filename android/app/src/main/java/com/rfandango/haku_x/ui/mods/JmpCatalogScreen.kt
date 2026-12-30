package com.rfandango.haku_x.ui.mods

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.*
import com.rfandango.haku_x.ui.common.*
import com.rfandango.haku_x.ui.library.GameDeltaDialog
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun JmpCatalogScreen(game: Game, disc: DiscInfo, page: ModsViewModel.Page,
  onBack: () -> Unit, reload: () -> Unit, toggle: (String, Boolean) -> Unit) {
  val app = LocalContext.current.applicationContext
  val repo = remember {
    JmpCatalog(File(app.filesDir, "jay-index-v1.json")) {
      app.assets.open(JmpCatalog.ASSET).bufferedReader().use { it.readText() }
    }
  }
  var current by remember { mutableStateOf<JmpIndex?>(null) }
  var refresh by remember { mutableIntStateOf(0) }
  var busy by remember { mutableStateOf(true) }
  var failed by remember { mutableStateOf(false) }
  var opened by remember { mutableStateOf<Pair<JmpIndex, JmpIndex.Row>?>(null) }
  LaunchedEffect(refresh) {
    busy = true
    failed = false
    try {
      val local = withContext(Dispatchers.IO) { repo.local() }
      current = local
      if (refresh != 0 || !local.fresh(System.currentTimeMillis())) {
        current = withContext(Dispatchers.IO) { repo.refresh(refresh != 0) }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      failed = true
    } finally { busy = false }
  }
  val index = current
  val rows = remember(index, disc.titleId) { index?.forGame(disc.titleId).orEmpty() }
  // No disc access just to browse unless a listed patch actually provides a checksum.
  val needCrc = rows.any { it.details!!.target.checksums.isNotEmpty() }
  val crc by produceState<Long?>(null, game.uri, needCrc) {
    if (needCrc) value = withContext(Dispatchers.IO) { runCatching { GameDelta.originalCrc(app, game) }.getOrDefault(-1L) }
  }
  BackHandler(onBack = onBack)
  SubScreen(stringResource(R.string.jmp_catalog), onBack, game.title + " · " + disc.titleIdText + "." + disc.version,
    actions = {
      TextButton(enabled = !busy, onClick = { refresh++ }) { Text(stringResource(R.string.jmp_refresh)) }
    }) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
      if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
      val state = when {
        busy -> stringResource(R.string.jmp_checking)
        failed -> stringResource(R.string.jmp_stale)
        index == null || index.checked == 0L -> stringResource(R.string.jmp_seed)
        else -> stringResource(R.string.jmp_cached, DateFormat.getDateTimeInstance(DateFormat.SHORT,
          DateFormat.SHORT).format(Date(index.checked)))
      }
      Hint("JayYardley · GitHub\n" + state)
      if (index != null && rows.isEmpty()) EmptyText(stringResource(R.string.jmp_empty_catalog))
      for (row in rows) key(row.path) {
        val info = requireNotNull(row.details)
        val target = info.target
        val checking = target.checksums.isNotEmpty() && crc == null
        val verifiedCrc = crc?.takeIf { it >= 0 }
        val error = target.mismatch(disc.titleId, disc.version, disc.regions, verifiedCrc)
        val status = when {
          error == JmpPatch.Problem.REGION -> R.string.jmp_region
          error == JmpPatch.Problem.CRC -> R.string.jmp_crc
          error != null -> R.string.jmp_title
          checking -> R.string.jmp_checking_crc
          target.checksums.isNotEmpty() && verifiedCrc != null -> R.string.jmp_matches
          target.regionMask != 0 && disc.regions != 0 && target.checksums.isEmpty() -> R.string.jmp_region_ok
          else -> R.string.jmp_check
        }
        val mod = remember(page.game.mods, row.path) {
          page.game.mods.firstOrNull { mod ->
            mod.sourceDigest != null && mod.jmpBlob != null &&
              mod.id == UserModPack.PREFIX + row.modId(mod.sourceDigest)
          }
        }
        val author = info.author.ifBlank { row.path.substringBefore('/') }
        val kind = row.name.substringAfter('{', "").substringBefore('}').ifBlank { row.name }
        val title = if (kind.equals("Misc", true) && info.description.isNotBlank()) info.description.take(76) else kind
        val edition = row.name.substringBefore('{', "").trim()
        val summary = listOf(edition, author, info.region, info.version).filter { it.isNotBlank() }.joinToString(" · ")
        HorizontalDivider()
        if (mod != null) {
          SwitchItem(title + " · " + stringResource(R.string.jmp_installed), summary,
            mod.id in page.enabledMods) { toggle(mod.id, it) }
        } else {
          ListItem(headlineContent = { Text(title) }, supportingContent = { Text(summary) })
        }
        if (info.description.isNotBlank() && !info.description.equals(title, true)) Hint(info.description)
        Text(stringResource(status), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium,
          color = when {
            error != null -> MaterialTheme.colorScheme.error
            status == R.string.jmp_check -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.primary
          })
        if (error == null && !checking) {
          val action = when {
            mod == null -> R.string.jmp_download
            mod.jmpBlob != row.blob -> R.string.jmp_update
            else -> R.string.jmp_reconfigure
          }
          TextButton(modifier = Modifier.padding(horizontal = 4.dp),
            onClick = { opened = requireNotNull(index) to row }) { Text(stringResource(action)) }
        }
      }
    }
  }
  opened?.let { (snapshot, row) ->
    GameDeltaDialog(game, disc, row, repo, snapshot) {
      opened = null
      reload()
    }
  }
}
