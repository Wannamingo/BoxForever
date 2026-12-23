package com.rfandango.haku_x.ui.library

import android.widget.Toast
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.*
import com.rfandango.haku_x.data.hdd.GameDataArchive
import com.rfandango.haku_x.data.hdd.HddStore
import com.rfandango.haku_x.data.hdd.Qcow2
import com.rfandango.haku_x.data.hdd.XboxHdd
import com.rfandango.haku_x.ui.common.*
import com.rfandango.haku_x.ui.settings.CloudSaveCatalogDialog
import com.rfandango.haku_x.ui.settings.SettingsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GameDetailsScreen(game: Game?, disc: DiscInfo?, icon: ImageBitmap?, loading: Boolean,
  organization: LibraryOrganization,
  onBack: () -> Unit, onLaunch: (Game) -> Unit, onLoadState: (Game, SaveStateStore, Int) -> Unit,
  onSettings: (Game, DiscInfo?, SettingsCategory) -> Unit, onMods: (Game, DiscInfo) -> Unit, onConvert: (Game) -> Unit,
  data: GameDataViewModel = viewModel(), onOnline: (() -> Unit)? = null, onlineUnverified: Boolean = false) {
  if (game == null) {
    SubScreen(title = stringResource(R.string.game_details_title), onBack = onBack) { padding ->
      Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
        if (loading) CircularProgressIndicator() else EmptyText(stringResource(R.string.game_details_unavailable))
      }
    }
    return
  }
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val presentation = remember { LibraryPresentation(context) }
  val key = remember(game.uri, disc) { GameOverrides.gameKey(disc?.titleId ?: 0, disc?.version ?: 0, game.relativePath) }
  val member = LibraryOrganization.key(disc)
  val groups by organization.state.collectAsStateWithLifecycle()
  var collections by remember { mutableStateOf(false) }
  var cloudVersions by remember { mutableStateOf(false) }
  if (collections && member != null) LibraryCollectionsDialog(organization, onDismiss = { collections = false }, gameKey = member)
  if (cloudVersions && member != null) CloudSaveCatalogDialog(onDismiss = { cloudVersions = false }, gameKey = member)
  val store = remember(key, game.uri) { SaveStateStore(context, key, game.uri.toString()) }
  val cloudRevision by com.rfandango.haku_x.data.CloudSaves.revision.collectAsStateWithLifecycle()
  var archiveRevision by remember(key) { mutableIntStateOf(0) }
  var importingSlot by remember(key) { mutableStateOf(false) }
  var preparingReport by remember(key) { mutableStateOf(false) }
  val openSlotArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) {
      importingSlot = true
      scope.launch {
        val result = withContext(Dispatchers.IO) {
          runCatching {
            val archive = java.io.File.createTempFile("shared-slot-", ".zip", context.cacheDir)
            try {
              com.rfandango.haku_x.data.SlotArchive.copyArchive(context, uri, archive)
              com.rfandango.haku_x.data.SlotArchive.restore(context, store, archive) { header ->
                val requested = header.slot
                if (!store.state(requested).exists()) requested
                else (1..SaveStateStore.SLOTS).firstOrNull { !store.state(it).exists() }
              }
            } finally {
              archive.delete()
            }
          }
        }
        importingSlot = false
        val slot = result.getOrNull()
        if (slot != null) {
          archiveRevision++
          com.rfandango.haku_x.data.CloudSaves.saved(context, store, slot, game.title)
        }
        val message = when {
          slot != null -> context.getString(R.string.state_archive_imported, SaveStateStore.label(context, slot))
          result.isSuccess -> context.getString(R.string.state_archive_import_unavailable)
          else -> context.getString(R.string.state_archive_error)
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
      }
    }
  }
  var launch by remember { mutableStateOf(false) }
  var states by remember { mutableStateOf(false) }
  var media by remember { mutableStateOf(false) }
  var transfer by remember { mutableStateOf(false) }
  var xdelta by remember { mutableStateOf(false) }
  if (xdelta && disc != null) GameDeltaDialog(game, disc) { xdelta = false }
  var hdTextures by remember { mutableStateOf(false) }
  if (hdTextures) GameHdTextureDialog(key) { hdTextures = false }
  if (transfer && disc != null) GameTransferDialog(game, disc) { transfer = false }
  if (media) GameMediaDialog(key) { media = false }
  var coverRevision by remember { mutableIntStateOf(0) }
  var changingCover by remember { mutableStateOf(false) }
  val cover = rememberGameCover(game, disc, presentation, coverRevision)
  var resumeRevision by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) { resumeRevision++; onPauseOrDispose {} }
  val overrides = remember(key) { GameOverrides(context, key) }
  var touchProfile by remember(key, resumeRevision) {
    mutableStateOf(TouchControlProfile.forGame(key, overrides[GameSetting.TOUCH_PROFILE]))
  }
  var showingTouchControls by remember(key) { mutableStateOf(false) }
  if (showingTouchControls) GameTouchControlsDialog(
    overrides = overrides,
    profile = touchProfile,
    onProfileChanged = { touchProfile = it },
    onDismiss = { showingTouchControls = false },
  )
  val canLoad = remember(store, cloudRevision, archiveRevision, resumeRevision) { store.saved().isNotEmpty() }
  val knownDisc = disc?.takeIf { it.titleId != 0L }
  val id = knownDisc?.titleIdText
  var dlc by remember { mutableStateOf(false) }
  if (dlc && id != null) GameDlcDialog(game.title, id) { dlc = false }
  val busy by data.busy.collectAsStateWithLifecycle()
  val pending by data.pending.collectAsStateWithLifecycle()
  val imageSource by data.imageSource.collectAsStateWithLifecycle()
  val notice by data.notice.collectAsStateWithLifecycle()
  val revision by data.revision.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(notice) { notice?.let { snackbar.showSnackbar(it); data.clearNotice() } }
  val hasData by produceState(false, id, revision, resumeRevision) {
    value = id != null && withContext(Dispatchers.IO) { GameDataArchive.hasData(XboxHdd.folder(HddStore(context).root, 1), id) }
  }
  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
    if (uri != null && id != null) data.export(uri, id)
  }
  val locations = remember { context.getSharedPreferences("game_data_locations", android.content.Context.MODE_PRIVATE) }
  var folder by remember(id) { mutableStateOf(id?.let { locations.getString(it, null) }) }
  val folderName by produceState<String?>(null, folder) {
    value = folder?.let { withContext(Dispatchers.IO) { runCatching {
      androidx.documentfile.provider.DocumentFile.fromTreeUri(context, Uri.parse(it))?.name
    }.getOrNull() } }
  }
  val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null && id != null) {
      runCatching { context.contentResolver.takePersistableUriPermission(uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }.onSuccess {
        folder = uri.toString()
        locations.edit().putString(id, folder).apply()
      }.onFailure { Toast.makeText(context, R.string.game_data_folder_unavailable, Toast.LENGTH_LONG).show() }
    }
  }
  val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && id != null) data.inspect(uri, id)
  }
  val importImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null && id != null) data.inspectImage(uri, id)
  }
  val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      changingCover = true
      val result = withContext(Dispatchers.IO) { runCatching { presentation.importCover(game, disc, uri) } }
      if (result.isSuccess) coverRevision++ else Toast.makeText(context, R.string.ui_library_cover_error, Toast.LENGTH_LONG).show()
      changingCover = false
    }
  }
  SubScreen(title = stringResource(R.string.game_details_title), subtitle = game.title, onBack = onBack, snackbar = snackbar) { padding ->
    Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
      Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        GameCover(icon, cover, Modifier.width(96.dp).height(144.dp), launchUri = game.uri)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
          Text(game.title, style = MaterialTheme.typography.titleLarge)
          if (id != null) Text("$id · v${disc?.version}", style = MaterialTheme.typography.bodyMedium)
            if (com.rfandango.haku_x.data.NetworkFolders.isNetwork(game.uri))
              Text(stringResource(R.string.network_disc_source), style = MaterialTheme.typography.bodyMedium)
          Text(game.relativePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (member != null) {
          val favorite = member in groups.favorites
          IconButton(onClick = { organization.toggleFavorite(member) }) {
            Icon(if (favorite) Icons.Filled.Star else Icons.Outlined.Star,
              stringResource(if (favorite) R.string.library_favorite_remove else R.string.library_favorite_add),
              tint = if (favorite) MaterialTheme.colorScheme.primary else LocalContentColor.current)
          }
        }
      }
      if (member != null) ActionItem(stringResource(R.string.library_collections),
        groups.collections.filter { member in it.titles }.joinToString { it.name }.ifBlank { null }, null) { collections = true }
      ActionItem(stringResource(R.string.game_details_play), null, Icons.Filled.PlayArrow) {
        if (presentation.launchMode == LibraryLaunchMode.START) onLaunch(game) else launch = true
      }
      if (onOnline != null) ListItem(
        headlineContent = { Text(stringResource(R.string.online_game_entry)) },
        supportingContent = { Text(stringResource(R.string.online_room_title)) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
        modifier = Modifier.clickable(onClick = onOnline),
      )
      if (onlineUnverified) Text(stringResource(R.string.online_game_unverified),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      ActionItem(stringResource(R.string.interface_graphics), stringResource(R.string.game_details_settings_desc), Icons.Filled.Settings,
        enabled = !loading || disc != null) { onSettings(game, disc, SettingsCategory.GRAPHICS) }
      ActionItem(stringResource(R.string.game_compatibility_section), null, null, enabled = !loading || disc != null) {
        onSettings(game, disc, SettingsCategory.SYSTEM)
      }
      ActionItem(stringResource(R.string.ui_category_controls), null, null, enabled = !loading || disc != null) {
        onSettings(game, disc, SettingsCategory.CONTROLS)
      }
      if (knownDisc != null) key(knownDisc.titleId) {
        val description by produceState<String?>(null) {
          value = GameSynopses.load(context.cacheDir)[knownDisc.titleId]?.overview.orEmpty()
        }
        Section(stringResource(R.string.ui_description_title))
        Text(
          when (val synopsis = description) {
            null -> stringResource(R.string.ui_description_loading)
            "" -> stringResource(R.string.ui_description_unavailable)
            else -> synopsis
          },
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
          style = MaterialTheme.typography.bodyMedium,
        )
      }
      ActionItem(stringResource(R.string.settings_section_controls), stringResource(touchProfile.labelRes), null,
        enabled = !loading || disc != null) { showingTouchControls = true }
      ActionItem(stringResource(R.string.library_menu_mods), stringResource(R.string.game_details_mods_desc), Icons.Filled.Star, enabled = id != null) {
        disc?.let { onMods(game, it) }
      }
      ActionItem(stringResource(R.string.game_xdelta_install), null, null, enabled = id != null) { xdelta = true }
      ActionItem(stringResource(R.string.game_hd_textures), null, null, enabled = id != null) { hdTextures = true }
      ActionItem(stringResource(R.string.library_menu_load_state), stringResource(R.string.game_details_states_desc), null,
        enabled = canLoad) { states = true }
      if (member != null && CloudSaves.isConnected(context)) {
        ActionItem(stringResource(R.string.cloud_versions_title), null, null) { cloudVersions = true }
      }
      ActionItem(stringResource(R.string.state_archive_import), stringResource(R.string.state_archive_import_hint), null,
        enabled = com.rfandango.haku_x.data.SlotArchive.gameKey.matches(key) && !importingSlot) {
        openSlotArchive.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
      }
      Section(stringResource(R.string.game_data_title))
      ActionItem(stringResource(R.string.game_transfer_title), null, null, enabled = id != null) { transfer = true }
      ActionItem(stringResource(R.string.game_dlc_install), null, null, enabled = id != null) { dlc = true }
      Hint(stringResource(R.string.game_data_desc))
      if (id != null && CloudSaves.isConnected(context)) {
        CloudGameDataItem(id.uppercase(java.util.Locale.ROOT))
      }
      if (id == null) Hint(stringResource(R.string.game_details_wait_id))
      ActionItem(stringResource(R.string.game_data_folder), folderName ?: stringResource(R.string.game_data_folder_desc), null,
        enabled = id != null && !busy) { chooseFolder.launch(folder?.let(Uri::parse)) }
      if (folder != null) ActionItem(stringResource(R.string.game_data_folder_clear), null, null, enabled = !busy) {
        id?.let { locations.edit().remove(it).apply() }; folder = null
      }
      ActionItem(stringResource(R.string.game_data_export), stringResource(R.string.game_data_export_desc), null,
        enabled = id != null && hasData && !busy) {
        if (folder != null && id != null) data.exportToFolder(Uri.parse(folder), id, game.title)
        else export.launch("${game.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80)}-${id}-saves.zip")
      }
      ActionItem(stringResource(R.string.game_data_import), stringResource(R.string.game_data_import_desc), null,
        enabled = id != null && !busy) { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
      ActionItem(stringResource(R.string.game_data_xemu), stringResource(R.string.game_data_xemu_desc), null,
        enabled = id != null && !busy) { importImage.launch(arrayOf("*/*")) }
      Section(stringResource(R.string.game_details_library))
      ActionItem(stringResource(R.string.ui_library_set_cover), null, null,
        enabled = (!loading || disc != null) && !changingCover) { pickCover.launch(arrayOf("image/*")) }
      val coverTitleId = disc?.titleId ?: 0L
      if (LibraryArtwork.catalogDirectory(coverTitleId) != null && cover?.custom != true) {
        ActionItem(stringResource(R.string.ui_library_retry_cover), null, null,
          enabled = cover != null && !changingCover) {
          scope.launch {
            changingCover = true
            try {
              if (LibraryArtwork.retry(context, coverTitleId)) {
                coverRevision++
              } else {
                snackbar.showSnackbar(context.getString(R.string.ui_library_retry_cover_failed))
              }
            } finally {
              changingCover = false
            }
          }
        }
      }
      if (cover?.custom == true) ActionItem(stringResource(R.string.ui_library_remove_cover), null, null,
        enabled = !changingCover) {
        scope.launch {
          changingCover = true
          val result = withContext(Dispatchers.IO) { runCatching { presentation.clearCustomCover(game, disc) } }
          coverRevision++
          if (result.isFailure) Toast.makeText(context, R.string.ui_library_cover_restore_error, Toast.LENGTH_LONG).show()
          changingCover = false
        }
      }
      ActionItem(stringResource(R.string.ux_media), null, null) { media = true }
      if (CompatibilityWebReport.available) {
        ActionItem(stringResource(R.string.compatibility_web_report_title), null, null) {
          CompatibilityWebReport.confirmation(context, CompatibilityWebReport.Draft(game.title, key)).show()
        }
      }
      ActionItem(stringResource(R.string.problem_report_title), null, null, enabled = !preparingReport) {
        preparingReport = true
        scope.launch {
          val format = ProblemReport.format(game.relativePath, game.kind == GameKind.FOLDER, disc?.isFullDump)
          val draft = withContext(Dispatchers.IO) {
            runCatching { ProblemReport.create(context, ProblemReport.Run(key, format)) }
          }
          preparingReport = false
          draft.onSuccess { ProblemReport.preview(context, it).show() }
            .onFailure { ProblemReport.failure(context) }
        }
      }
      ActionItem(stringResource(R.string.game_pin_shortcut), null, null) {
        scope.launch {
          val image = withContext(Dispatchers.IO) { GameShortcuts.cover(context, game, disc) }
          val result = GameShortcuts(context).pin(game, disc, image)
          val message = when (result) {
            GameShortcuts.Result.REQUESTED -> null
            GameShortcuts.Result.UPDATED -> R.string.game_pin_shortcut_updated
            GameShortcuts.Result.UNSUPPORTED -> R.string.game_pin_shortcut_unsupported
            GameShortcuts.Result.FAILED -> R.string.game_pin_shortcut_failed
          }
          message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
      }
      if (disc?.isFullDump == true && game.kind == GameKind.IMAGE) {
        ActionItem(stringResource(R.string.library_menu_convert), null, Icons.Filled.Build) { onConvert(game) }
      }
      Spacer(Modifier.height(24.dp))
    }
  }
  if (launch) GameLaunchDialog(game, disc, onLaunch, onLoadState, onDismiss = { launch = false },
    autoResume = presentation.launchMode == LibraryLaunchMode.RESUME)
  if (states) LoadStatesDialog(game.title, store, onLoad = { states = false; onLoadState(game, store, it) },
    onDismiss = { states = false; archiveRevision++ })
  imageSource?.takeIf { it.titleId == id && !busy }?.let { source ->
    val date = java.text.DateFormat.getDateTimeInstance()
    val active: Pair<Qcow2.Snapshot?, String> = null to stringResource(R.string.game_data_xemu_active)
    val snapshots = source.snapshots.sortedByDescending(Qcow2.Snapshot::timeMillis).map {
      it to "${it.name.ifBlank { it.id }} · ${date.format(java.util.Date(it.timeMillis))}"
    }
    ChoiceDialog(title = stringResource(R.string.game_data_xemu_version), options = listOf(active) + snapshots,
      current = null, onPick = data::selectImageSource, onDismiss = data::dismissImageSource)
  }
  pending?.takeIf { it.titleId == id }?.let { item ->
    val foreign = if (item.plan.kind != null) "" else "\n" + context.getString(
      if (item.canResign) R.string.hdd_saves_import_foreign else R.string.hdd_saves_import_foreign_nokeys)
    ConfirmDialog(title = stringResource(R.string.hdd_saves_import_title),
      text = stringResource(R.string.game_data_confirm, game.title, item.titleId, item.plan.files, item.plan.replaced) + foreign,
      confirm = stringResource(R.string.hdd_saves_import_go), onConfirm = data::restore, onDismiss = data::cancelImport)
  }
  if (busy) AlertDialog(onDismissRequest = {},
    properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    title = { Text(stringResource(R.string.game_data_working)) },
    text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
}
