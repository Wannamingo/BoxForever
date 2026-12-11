package com.rfandango.haku_x.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.LibraryLaunchMode
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.XboxMemory
import com.rfandango.haku_x.ui.common.rememberFocusOnShow
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LaunchState(val store: SaveStateStore, val latest: SaveStateStore.SavedState?, val canResume: Boolean)

/** Shared by the full library, search results and recent-game cards. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GameLaunchDialog(
  game: Game,
  disc: DiscInfo?,
  onLaunch: (Game) -> Unit,
  onLoadState: (Game, SaveStateStore, Int) -> Unit,
  onDismiss: () -> Unit,
  resolveDisc: (suspend (Game) -> DiscInfo?)? = null,
  autoResume: Boolean = false,
) {
  val context = LocalContext.current
  val configuration = LocalConfiguration.current
  val landscape = configuration.screenWidthDp > configuration.screenHeightDp
  val key = GameOverrides.gameKey(disc?.titleId ?: 0L, disc?.version ?: 0L, game.relativePath)
  var store by remember(game.uri, key) { mutableStateOf<SaveStateStore?>(null) }
  var latest by remember(game.uri, key) { mutableStateOf<SaveStateStore.SavedState?>(null) }
  var checking by remember(game.uri, key) { mutableStateOf(true) }
  var failed by remember(game.uri, key) { mutableStateOf(false) }
  var initialCheck by remember(game.uri, key) { mutableStateOf(true) }
  var showCheckProgress by remember(game.uri, key) { mutableStateOf(false) }
  var autoRejected by remember(game.uri) { mutableStateOf(false) }
  var rememberChoice by remember(game.uri) { mutableStateOf(false) }
  val presentation = remember(context) { LibraryPresentation(context) }
  val scope = rememberCoroutineScope()

  val cloudRevision by com.rfandango.haku_x.data.CloudSaves.revision.collectAsState()
  LaunchedEffect(game.uri, key, cloudRevision) {
    val result = withContext(Dispatchers.IO) {
      runCatching {
        val identified = disc ?: resolveDisc?.invoke(game)
        val matchedKey = GameOverrides.gameKey(identified?.titleId ?: 0L, identified?.version ?: 0L, game.relativePath)
        val states = SaveStateStore(context, matchedKey, game.uri.toString())
        states.locked {
          val saved = states.latest()
          val validHeader = autoResume && saved != null && XboxMemory.savedRamMb(states.state(saved.slot),
            identified?.titleId?.takeIf { it != 0L }) != null
          LaunchState(states, saved, validHeader)
        }
      }
    }
    val found = result.getOrNull()
    autoRejected = autoResume && found?.latest != null && !found.canResume
    if (initialCheck) {
      initialCheck = false
      if (found != null && found.latest == null) {
        onDismiss()
        onLaunch(game)
        return@LaunchedEffect
      }
      if (found != null && found.canResume) {
        onDismiss()
        onLoadState(game, found.store, checkNotNull(found.latest).slot)
        return@LaunchedEffect
      }
    }
    store = found?.store
    latest = found?.latest
    failed = result.isFailure
    checking = false
  }
  LaunchedEffect(game.uri, key, initialCheck, autoResume) {
    if (initialCheck && !autoResume) {
      delay(700)
      showCheckProgress = true
    }
  }
  if (initialCheck) {
    if (autoResume) BackHandler(onBack = onDismiss)
    if (showCheckProgress) AlertDialog(
      onDismissRequest = onDismiss,
      title = { Text(stringResource(R.string.library_launch_title, game.title)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text(stringResource(R.string.library_launch_checking))
          LinearProgressIndicator(Modifier.fillMaxWidth())
        }
      },
      confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
    return
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = if (landscape) Modifier.widthIn(max = 540.dp).fillMaxWidth(.9f) else Modifier,
    properties = DialogProperties(usePlatformDefaultWidth = !landscape),
    title = {
      Text(stringResource(R.string.library_launch_title, game.title), maxLines = 3, overflow = TextOverflow.Ellipsis)
    },
    text = {
      Column(
        Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(stringResource(R.string.library_launch_message))
        when {
          checking -> {
            Text(stringResource(R.string.library_launch_checking))
            LinearProgressIndicator(Modifier.fillMaxWidth())
          }
          failed -> Text(stringResource(R.string.library_launch_check_failed))
          latest == null -> Text(stringResource(R.string.library_launch_no_state))
          else -> latest?.let { saved ->
            val locale = configuration.locales[0]
            val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(saved.modifiedAt))
            Text(
              stringResource(R.string.library_launch_last_detail, saved.metadata.label(context, saved.slot), date),
              style = MaterialTheme.typography.bodySmall,
            )
          }
        }
        if (autoRejected) Text(stringResource(R.string.library_launch_auto_unavailable),
          color = MaterialTheme.colorScheme.error)
        if (!checking) Row(
          Modifier.fillMaxWidth().toggleable(rememberChoice, role = Role.Checkbox, onValueChange = { rememberChoice = it })
            .padding(vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Checkbox(checked = rememberChoice, onCheckedChange = null)
          Text(stringResource(R.string.library_launch_remember))
        }
      }
    },
    confirmButton = {
      FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        OutlinedButton(
          onClick = {
            if (rememberChoice) presentation.launchMode = LibraryLaunchMode.START
            onDismiss()
            onLaunch(game)
          },
          enabled = !checking,
          modifier = if (!checking && (latest == null || autoRejected)) Modifier.focusRequester(rememberFocusOnShow()) else Modifier,
        ) { Text(stringResource(R.string.library_launch_new)) }
        Button(
          enabled = !checking && latest != null && !autoRejected,
          modifier = if (!checking && latest != null && !autoRejected) Modifier.focusRequester(rememberFocusOnShow()) else Modifier,
          onClick = {
            val states = store
            if (!checking && states != null) {
              checking = true
              scope.launch {
                // A removed state must never turn a requested resume into a cold start.
                val result = withContext(Dispatchers.IO) { runCatching { states.locked { states.latest() } } }
                val saved = result.getOrNull()
                if (saved != null) {
                  if (rememberChoice) presentation.launchMode = LibraryLaunchMode.RESUME
                  onDismiss()
                  onLoadState(game, states, saved.slot)
                } else {
                  latest = null
                  failed = result.isFailure
                  checking = false
                }
              }
            }
          },
        ) { Text(stringResource(R.string.library_launch_latest)) }
      }
    },
  )
}
