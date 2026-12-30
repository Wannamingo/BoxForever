package com.rfandango.haku_x.ui.settings

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ListItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.GpuDriverHelper
import com.rfandango.haku_x.NativeCoreActivity
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ReplayBuffer
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.LibraryArtwork
import com.rfandango.haku_x.data.LibraryLaunchMode
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.data.Logs
import com.rfandango.haku_x.data.PreviousVersion
import com.rfandango.haku_x.data.RenderScale
import com.rfandango.haku_x.data.Storage
import com.rfandango.haku_x.data.Updates
import com.rfandango.haku_x.ui.common.ActionItem
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.DeleteButton
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.Section
import com.rfandango.haku_x.ui.common.SwitchItem
import com.rfandango.haku_x.ui.common.notify
import com.rfandango.haku_x.ui.theme.AppTheme
import com.rfandango.haku_x.ui.theme.appInDarkTheme
import com.rfandango.haku_x.ui.update.UpdateDialog
import com.rfandango.haku_x.ui.update.ProjectSupportActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.GregorianCalendar

/** What the core reads at game start, plus the games folders the library scans. */
@Composable
fun SettingsScreen(
  onBack: () -> Unit,
  onEditControls: () -> Unit,
  onControllers: () -> Unit,
  onHardDisk: () -> Unit,
  onGpuDriver: () -> Unit,
  onHudSettings: () -> Unit,
  /** The first-start screen again: the xemu-based release's data brought over. */
  onMigrate: () -> Unit,
  onGameSettings: (() -> Unit)? = null,
  /** Insignia's setup wizard (Xbox Live). */
  onInsignia: () -> Unit,
) {
  val context = LocalContext.current
  val prefs = remember { AppPrefs(context) }
  val libraryUi = remember { LibraryPresentation(context) }
  // the xemu-based release left its data here: its migration can run again
  val previous by produceState(false) { value = withContext(Dispatchers.IO) { PreviousVersion(context).find() != null } }
  val scope = rememberCoroutineScope()

  var showBasics by remember { mutableStateOf(prefs.showBasicSettings) }
  var showBasicsHelp by remember { mutableStateOf(false) }
  var layoutRevision by remember { mutableIntStateOf(0) }
  val hudPreferences = remember { com.rfandango.haku_x.data.HudPreferences(context) }
  var showFps by remember { mutableStateOf(hudPreferences.read(prefs.showFps).enabled) }
  androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
    layoutRevision++
    showFps = hudPreferences.read(prefs.showFps).enabled
    onPauseOrDispose {}
  }
  val sound = remember { com.rfandango.haku_x.data.ExperienceStore(context) }
  var folders by remember { mutableStateOf(prefs.gamesFolders) }
  var launchMode by remember { mutableStateOf(libraryUi.launchMode) }
  var launchModeDialog by remember { mutableStateOf(false) }
  var libraryHaptics by remember { mutableStateOf(libraryUi.libraryHaptics) }
  var fullscreen by remember { mutableStateOf(prefs.fullscreen) }
  var showLegacyMigration by rememberSaveable { mutableStateOf(false) }
  var replacing by remember { mutableStateOf<Uri?>(null) }     /* the folder a pick replaces; null: adds */
  var removing by remember { mutableStateOf<Uri?>(null) }
  var uncapped by remember { mutableStateOf(prefs.uncapped) }
  var frameRateLimit by remember { mutableIntStateOf(prefs.frameRateLimit) }
  var frameRateDialog by remember { mutableStateOf(false) }
  var asyncShaders by remember { mutableStateOf(prefs.asyncShaders) }
  var prebuildShaders by remember { mutableStateOf(prefs.prebuildShaders) }
  var showHitches by remember { mutableStateOf(prefs.showHitches) }
  var scale by remember { mutableFloatStateOf(prefs.renderScale) }
  var aspect by remember { mutableStateOf(prefs.aspectRatio) }
  var replayDuration by remember { mutableIntStateOf(prefs.replayDuration) }
  var replayDurationDialog by remember { mutableStateOf(false) }
  var horPlus by remember { mutableStateOf(prefs.horPlus) }
  var fxaa by remember { mutableStateOf(prefs.fxaa) }
  var upscale by remember { mutableStateOf(prefs.upscaleFilter) }
  var upscaleDialog by remember { mutableStateOf(false) }
  var format by remember { mutableStateOf(prefs.screenFormat) }
  var p480 by remember { mutableStateOf(prefs.video480p) }
  var p720 by remember { mutableStateOf(prefs.video720p) }
  var i1080 by remember { mutableStateOf(prefs.video1080i) }
  var pal60 by remember { mutableStateOf(prefs.pal60) }
  var avPack by remember { mutableStateOf(prefs.avPack) }
  var language by remember { mutableStateOf(prefs.language) }
  var languageDialog by remember { mutableStateOf(false) }
  var clockOffset by remember { mutableStateOf(prefs.clockOffset) }
  var clockDialog by remember { mutableStateOf(false) }
  var updateChecking by remember { mutableStateOf(false) }
  var updateRelease by remember { mutableStateOf<Updates.Release?>(null) }
  var formatDialog by remember { mutableStateOf(false) }
  var cableDialog by remember { mutableStateOf(false) }
  var aspectDialog by remember { mutableStateOf(false) }
  val driver = remember { driverLabel(context) }       /* read again when back from its screen */
  var scaleDialog by remember { mutableStateOf(false) }
  val theme by AppTheme.mode.collectAsState()
  var themeDialog by remember { mutableStateOf(false) }
  var uiLanguageDialog by remember { mutableStateOf(false) }
  var uiLanguage by remember { mutableStateOf(com.rfandango.haku_x.data.UiLanguage.current(context)) }
  val dark = appInDarkTheme()

  val snackbar = remember { SnackbarHostState() }
  val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
    val old = replacing
    replacing = null
    if (uri != null) {
      Storage.persistPermission(context, uri)
      if (!Storage.hasReadPermission(context, uri)) Storage.persistPermission(context, uri, write = false)
      if (Storage.hasReadPermission(context, uri)) {
        prefs.gamesFolders = if (old != null) folders.map { if (it == old) uri else it } else folders + uri
        folders = prefs.gamesFolders
        if (old != null && old !in folders) Storage.releasePermission(context, old)
      } else {
        snackbar.notify(scope, context.getString(R.string.migration_folder_permission))
      }
    }
  }
  fun addGamesFolder() {
    replacing = null
    pickFolder.launch(folders.lastOrNull())
  }
  if (showLegacyMigration) LegacyMigrationWizard(onClose = { showLegacyMigration = false },
    addFolder = ::addGamesFolder, folderCount = folders.size)
  /* The folder the logs' ZIP goes to (data/Logs.kt). */
  val pickLogsFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
    if (uri != null) {
      snackbar.notify(scope, context.getString(R.string.settings_export_logs_working))
      scope.launch {
        val name = withContext(Dispatchers.IO) { Logs.export(context, uri) }
        snackbar.notify(
          scope,
          if (name != null) context.getString(R.string.settings_export_logs_done, name)
          else context.getString(R.string.settings_export_logs_failed),
        )
      }
    }
  }
  val pickCoversFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
    if (uri != null) scope.launch {
      val name = "BoxForever-covers-" + System.currentTimeMillis()
      val count = withContext(Dispatchers.IO) { runCatching { LibraryArtwork.export(context, uri, name) }.getOrNull() }
      snackbar.notify(scope, when (count) {
        null -> context.getString(R.string.library_cover_export_failed)
        0 -> context.getString(R.string.library_cover_export_empty)
        else -> context.getString(R.string.library_cover_export_done, name, count)
      })
    }
  }
  fun selectBasics(value: Boolean) {
    prefs.showBasicSettings = value
    showBasics = value
  }
  fun applyProfile(profile: com.rfandango.haku_x.data.GraphicsProfile) {
    prefs.applyGraphicsProfile(profile)
    scale = prefs.renderScale
    fxaa = prefs.fxaa
    upscale = prefs.upscaleFilter
    frameRateLimit = prefs.frameRateLimit
  }
  SettingsLayout(
    title = stringResource(R.string.settings_title), onBack = onBack, snackbar = snackbar,
    entries = GlobalSettingsIndex.filter { it.title != R.string.settings_migrate || previous } +
      SettingsEntry(R.string.settings_about_title, SettingsCategory.APP, "about support поддержка"),
    searchValue = { id ->
      when (id) {
        R.string.settings_gpu_driver_title -> driver
        R.string.settings_fps_limit -> fpsLimitLabel(frameRateLimit)
        R.string.settings_uncap -> stringResource(if (uncapped) R.string.game_settings_on else R.string.game_settings_off)
        R.string.settings_scale -> RenderScale.format(scale) + "×"
        R.string.settings_upscale -> stringResource(upscaleLabel(upscale))
        R.string.settings_async_shaders -> stringResource(if (asyncShaders) R.string.center_bg else R.string.center_off)
        R.string.settings_show_fps -> stringResource(if (showFps) R.string.center_on else R.string.center_off)
        R.string.settings_aspect -> stringResource(aspectLabel(aspect))
        R.string.settings_screen_format -> stringResource(formatLabel(format))
        R.string.settings_language -> languageLabel(language)
        R.string.settings_games_folder_add -> stringResource(R.string.ux_folder_count, folders.size)
        R.string.library_launch_ask -> stringResource(launchMode.labelRes)
        R.string.ui_library_haptics -> stringResource(if (libraryHaptics) R.string.game_settings_on else R.string.game_settings_off)
        R.string.replay_duration -> replayDurationLabel(replayDuration)
        R.string.extra_brightness -> "${prefs.picture(com.rfandango.haku_x.data.PictureControl.BRIGHTNESS)}%"
        R.string.extra_contrast -> "${prefs.picture(com.rfandango.haku_x.data.PictureControl.CONTRAST)}%"
        R.string.extra_saturation -> "${prefs.picture(com.rfandango.haku_x.data.PictureControl.SATURATION)}%"
        R.string.extra_gamma -> "${prefs.picture(com.rfandango.haku_x.data.PictureControl.GAMMA)}%"
        R.string.extra_sharpness -> "${prefs.picture(com.rfandango.haku_x.data.PictureControl.SHARPNESS)}%"
        else -> null
      }
    },
    otherScopeLabel = stringResource(R.string.ui_scope_game), onOtherScope = onGameSettings,
    actions = { RestartGameAction() },
    showBasics = showBasics,
    onShowBasics = ::selectBasics,
    basics = { openTranslation ->
      Section(stringResource(R.string.performance327))
      val autoField=com.rfandango.haku_x.data.ExperienceSetting.AUTO_PERFORMANCE
      var autoEnabled by remember { mutableStateOf(sound.effective().enabled(autoField)) }
      SwitchItem(stringResource(R.string.exp_auto_performance),stringResource(R.string.center_auto_note),autoEnabled) { enabled ->
        runCatching { sound.set(autoField,if(enabled) 1 else 0) }
          .onSuccess { autoEnabled=enabled }
          .onFailure { snackbar.notify(scope,context.getString(R.string.extra_save_failed)) }
      }
      if(!autoEnabled) {
        ListItem(headlineContent={ Text(stringResource(R.string.settings_fps_limit)) },
          supportingContent={ Text(fpsLimitLabel(frameRateLimit)+" · "+stringResource(R.string.restart327)) },
          modifier=Modifier.clickable { frameRateDialog=true })
        GraphicsProfileRow(com.rfandango.haku_x.data.GraphicsOptions(scale, fxaa, upscale, frameRateLimit),
        compact = true, onApply = ::applyProfile)
      }
      Section(stringResource(R.string.interface_graphics))
      ListItem(headlineContent={ Text(stringResource(R.string.extra_hud)) },modifier=Modifier.clickable(onClick=onHudSettings))
      ListItem(headlineContent = { Text(stringResource(R.string.settings_aspect)) },
        supportingContent = { Text(stringResource(aspectLabel(aspect))) },
        modifier = Modifier.clickable { aspectDialog = true })
      Section(stringResource(R.string.exp_audio))
      val volumeField = com.rfandango.haku_x.data.ExperienceSetting.VOLUME
      var volume by remember { mutableIntStateOf(sound.effective()[volumeField]) }
      IntSettingSlider(stringResource(experienceLabel(volumeField)), volume, 0..100, { "$it%" }, step = 5) {
        runCatching { sound.set(volumeField, it) }.onSuccess { _ -> volume = it }
          .onFailure { snackbar.notify(scope, context.getString(R.string.extra_save_failed)) }
      }
      ListItem(
        headlineContent = { Text(stringResource(R.string.tr_panel)) },
        leadingContent = { CenterMark(Mark.TRANSLATION, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(18.dp)) },
        modifier = Modifier.clickable(onClick = openTranslation),
      )
      Section(stringResource(R.string.ui_category_controls))
      ListItem(headlineContent={ Text(stringResource(R.string.controllers_title)) },modifier=Modifier.clickable(onClick=onControllers))
      val visibleButtons by produceState<Int?>(null, layoutRevision) {
        value = withContext(Dispatchers.IO) {
          val metrics = context.resources.displayMetrics
          com.rfandango.haku_x.overlay.OverlayStore.load(context, metrics.widthPixels.toFloat(),
            metrics.heightPixels.toFloat()).controls.values.count { it.visible }
        }
      }
      ListItem(headlineContent = { Text(stringResource(R.string.settings_overlay)) },
        supportingContent = { Text(visibleButtons?.let { stringResource(R.string.ux_overlay_button_count, it) }
          ?: stringResource(R.string.settings_overlay_desc)) },
        modifier = Modifier.clickable(onClick = onEditControls))
      Section(stringResource(R.string.interface_saves))
      PlayOptionsSection()
      ListItem(headlineContent={ Text(stringResource(R.string.hdd_title)) },modifier=Modifier.clickable(onClick=onHardDisk))
      Section(stringResource(R.string.network327))
      ListItem(headlineContent={ Text(stringResource(R.string.insignia_title)) },modifier=Modifier.clickable(onClick=onInsignia))
      Section(stringResource(R.string.center_ui))
      ListItem(headlineContent={ Text(stringResource(R.string.settings_theme)) },
        supportingContent={ Text(stringResource(themeLabel(theme))) },modifier=Modifier.clickable { themeDialog=true })
      SwitchItem(stringResource(R.string.settings_fullscreen),null,fullscreen) { fullscreen=it; prefs.fullscreen=it }
      Section(stringResource(R.string.interface_library))
      ListItem(headlineContent = { Text(stringResource(R.string.settings_section_games)) },
        supportingContent = { Text(if (folders.isEmpty()) stringResource(R.string.ux_folder_count, 0)
          else folders.joinToString("\n") { Storage.folderLabel(context, it) }) },
        modifier = Modifier.clickable(onClick = ::addGamesFolder))
      androidx.compose.material3.TextButton(onClick = { showLegacyMigration = true }) {
        Text(stringResource(R.string.migration_title))
      }
      androidx.compose.material3.Button(onClick = { selectBasics(false) }) { Text(stringResource(R.string.advanced327)) }
      androidx.compose.material3.TextButton(onClick = { showBasicsHelp = true }) { Text(stringResource(R.string.ux_details)) }
    },
  ) { category, panel ->
    if (panel == Panel.LAUNCH) SettingsGroup(true) { PlayOptionsSection() }
    if (panel == Panel.HOME) {
      GraphicsProfileRow(com.rfandango.haku_x.data.GraphicsOptions(scale, fxaa, upscale, frameRateLimit),
        onApply = ::applyProfile)
    }
    if (panel == Panel.FPS) Hint(stringResource(R.string.game_restart_fps_hint))
    if (panel == Panel.AUTO) ExperienceSettingsSection(category, panel = panel, autoOnly = true)
    if (panel == Panel.MENU_AUDIO) MenuAudioSettings()
    if (panel == Panel.KEYBOARD) KeyboardSettings()
    SettingsGroup(panel == Panel.APPEARANCE) {
      SettingsTarget(R.string.settings_theme) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_theme)) },
          supportingContent = { Text(stringResource(themeLabel(theme))) },
          modifier = Modifier.clickable { themeDialog = true },
        )
      }
      SettingsTarget(R.string.settings_fullscreen) {
        SwitchItem(
          title = stringResource(R.string.settings_fullscreen),
          summary = stringResource(R.string.settings_fullscreen_desc),
          checked = fullscreen,
          onChange = { fullscreen = it; prefs.fullscreen = it },
        )
      }
      SettingsTarget(R.string.ui_app_language) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.ui_app_language)) },
          supportingContent = { Text(stringResource(when (uiLanguage) {
            "ru" -> R.string.ui_language_ru
            "en" -> R.string.ui_language_en
            "es" -> R.string.ui_language_es
            "pt-BR" -> R.string.ui_language_pt_br
            else -> R.string.ui_language_system
          }) + ". " + stringResource(R.string.ui_app_language_desc)) },
          modifier = Modifier.clickable { uiLanguageDialog = true },
        )
      }
    }
    SettingsGroup(panel == Panel.LAUNCH) {
      SettingsTarget(R.string.library_launch_ask) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.library_launch_ask)) },
          supportingContent = { Text(stringResource(launchMode.labelRes)) },
          modifier = Modifier.clickable { launchModeDialog = true },
        )
      }
      if (launchModeDialog) ChoiceDialog(
        title = stringResource(R.string.library_launch_ask),
        options = LibraryLaunchMode.entries.map { it to stringResource(it.labelRes) },
        current = launchMode,
        onPick = { launchMode = it; libraryUi.launchMode = it; launchModeDialog = false },
        onDismiss = { launchModeDialog = false },
      )
      SettingsTarget(R.string.ui_library_haptics) {
        SwitchItem(
          title = stringResource(R.string.ui_library_haptics),
          summary = stringResource(R.string.ui_library_haptics_desc),
          checked = libraryHaptics,
          onChange = { libraryHaptics = it; libraryUi.libraryHaptics = it },
        )
      }
    }
    SettingsGroup(panel == Panel.FOLDERS) {
      SettingsTarget(R.string.library_cover_export) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.library_cover_export)) },
          supportingContent = { Text(stringResource(R.string.library_cover_export_desc)) },
          modifier = Modifier.clickable { pickCoversFolder.launch(null) },
        )
      }
      for (f in folders) {
        SettingsTarget(R.string.settings_games_folder_remove) {
          ListItem(
            headlineContent = { Text(Storage.folderLabel(context, f)) },
            supportingContent = { Text(Storage.folderPlace(context, f)) },
            trailingContent = if (folders.size > 1) {
              { DeleteButton(onClick = { removing = f }, description = stringResource(R.string.settings_games_folder_remove)) }
            } else {
              null
            },
            modifier = Modifier.clickable {
              replacing = f
              pickFolder.launch(f)
            },
          )
        }
      }
      SettingsTarget(R.string.settings_games_folder_add) {
        ActionItem(
          title = stringResource(R.string.settings_games_folder_add),
          summary = stringResource(R.string.settings_games_folder_add_desc),
          icon = Icons.Filled.Add,
        ) { addGamesFolder() }
      }
    }
    SettingsGroup(panel == Panel.MEDIA) {
      SettingsTarget(R.string.replay_duration) {
        val supported = Build.VERSION.SDK_INT >= 29
        ListItem(
          headlineContent = { Text(stringResource(R.string.replay_duration)) },
          supportingContent = {
            Text(if (supported) replayDurationLabel(replayDuration) + ". " + stringResource(R.string.replay_duration_next)
              else stringResource(R.string.replay_requires_android10))
          },
          modifier = Modifier.clickable(enabled = supported) { replayDurationDialog = true },
        )
      }
    }
    SettingsGroup(panel == Panel.TOUCH) {
      SettingsTarget(R.string.settings_overlay) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_overlay)) },
          supportingContent = { Text(stringResource(R.string.settings_overlay_desc)) },
          modifier = Modifier.clickable(onClick = onEditControls),
        )
      }
    }
    SettingsGroup(panel == Panel.PAD) {
      androidx.compose.material3.TextButton(onClick={PadInspector(context,false){}.show()}) { Text(stringResource(R.string.pad_test)) }
      SettingsTarget(R.string.controllers_title) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.controllers_title)) },
          supportingContent = { Text(stringResource(R.string.controllers_settings_desc)) },
          modifier = Modifier.clickable(onClick = onControllers),
        )
      }
      TouchLookSettings()

    }
    SettingsGroup(panel == Panel.RATIO) {
      SettingsTarget(R.string.settings_aspect) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_aspect)) },
          supportingContent = {
            Text(stringResource(aspectLabel(aspect)) + ". " + stringResource(R.string.settings_applies_next_start))
          },
          modifier = Modifier.clickable { aspectDialog = true },
        )
      }
      SettingsTarget(R.string.settings_horplus) {
        SwitchItem(
          title = stringResource(R.string.settings_horplus),
          summary = stringResource(R.string.settings_horplus_desc),
          checked = horPlus,
          onChange = { horPlus = it; prefs.horPlus = it },
        )
      }
    }
    SettingsGroup(panel == Panel.HUD) {
      SettingsTarget(R.string.settings_show_fps) {
        SwitchItem(
          title = stringResource(R.string.settings_show_fps),
          summary = stringResource(R.string.settings_show_fps_desc),
          checked = showFps,
          onChange = { enabled ->
            runCatching { hudPreferences.write(hudPreferences.read(enabled).copy(enabled = enabled)) }
              .onSuccess { showFps = enabled; prefs.showFps = enabled }
              .onFailure { snackbar.notify(scope, context.getString(R.string.extra_save_failed)) }
          },
        )
      }
      SettingsTarget(R.string.extra_hud) {
        ListItem(headlineContent = { Text(stringResource(R.string.extra_hud)) },
          supportingContent = { Text(stringResource(R.string.extra_hud_desc)) },
          modifier = Modifier.clickable(onClick = onHudSettings))
      }
      if (BuildConfig.DEBUG) {
        SettingsTarget(R.string.settings_show_hitches) {
          SwitchItem(
            title = stringResource(R.string.settings_show_hitches),
            summary = stringResource(R.string.settings_show_hitches_desc),
            checked = showHitches,
            onChange = { showHitches = it; prefs.showHitches = it },
          )
        }
      }
    }
    SettingsGroup(panel == Panel.BACKUP) {
      SettingsBackupSection()
    }
    SettingsGroup(panel == Panel.CLOUD) {
      SettingsTarget(R.string.state_cloud_title) {
        Column { CloudSavesSection() }
      }
    }
    SettingsGroup(panel == Panel.BACKUP) {
      SettingsTarget(R.string.migration_title) {
        ListItem(headlineContent = { Text(stringResource(R.string.migration_title)) },
          supportingContent = { Text(stringResource(R.string.migration_entry)) },
          modifier = Modifier.clickable { showLegacyMigration = true })
      }
    }
    SettingsGroup(panel == Panel.DISK) {
      SettingsTarget(R.string.hdd_title) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.hdd_title)) },
          supportingContent = { Text(stringResource(R.string.hdd_settings_desc)) },
          modifier = Modifier.clickable(onClick = onHardDisk),
        )
      }
      if (previous) {
        SettingsTarget(R.string.settings_migrate) {
          ListItem(
            headlineContent = { Text(stringResource(R.string.settings_migrate)) },
            supportingContent = { Text(stringResource(R.string.settings_migrate_desc)) },
            modifier = Modifier.clickable(onClick = onMigrate),
          )
        }
      }
    }
    SettingsGroup(panel == Panel.CONSOLE) {
      SettingsTarget(R.string.settings_language) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_language)) },
          supportingContent = {
            Text(
              languageLabel(language) + ". " + stringResource(R.string.settings_language_desc)
            )
          },
          modifier = Modifier.clickable { languageDialog = true },
        )
      }
      SettingsTarget(R.string.settings_clock) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_clock)) },
          supportingContent = { Text(clockLabel(clockOffset) + ". " + stringResource(R.string.settings_clock_desc)) },
          modifier = Modifier.clickable { clockDialog = true },
        )
      }
    }
    SettingsGroup(panel == Panel.NETWORK) {
      NetworkSettings(prefs, onInsignia)
    }
    SettingsGroup(panel == Panel.VIDEO) {
      Hint(stringResource(R.string.settings_console_video_desc))
      SettingsTarget(R.string.settings_screen_format) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_screen_format)) },
          supportingContent = { Text(stringResource(formatLabel(format))) },
          modifier = Modifier.clickable { formatDialog = true },
        )
      }
      SettingsTarget(R.string.settings_480p) {
        SwitchItem(
          title = stringResource(R.string.settings_480p),
          summary = stringResource(R.string.settings_480p_desc),
          checked = p480,
          onChange = { p480 = it; prefs.video480p = it },
        )
      }
      SettingsTarget(R.string.settings_720p) {
        SwitchItem(
          title = stringResource(R.string.settings_720p),
          summary = stringResource(R.string.settings_720p_desc),
          checked = p720,
          onChange = { p720 = it; prefs.video720p = it },
        )
      }
      SettingsTarget(R.string.settings_1080i) {
        SwitchItem(
          title = stringResource(R.string.settings_1080i),
          summary = stringResource(R.string.settings_1080i_desc),
          checked = i1080,
          onChange = { i1080 = it; prefs.video1080i = it },
        )
      }
      SettingsTarget(R.string.settings_pal60) {
        SwitchItem(
          title = stringResource(R.string.settings_pal60),
          summary = stringResource(R.string.settings_pal60_desc),
          checked = pal60,
          onChange = { pal60 = it; prefs.pal60 = it },
        )
      }
      SettingsTarget(R.string.settings_av_cable) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_av_cable)) },
          supportingContent = { Text(stringResource(cableLabel(avPack))) },
          modifier = Modifier.clickable { cableDialog = true },
        )
      }
    }
    SettingsGroup(panel == Panel.DRIVER) {
      // Every device may manually select or import a driver through the isolated loader.
      SettingsTarget(R.string.settings_gpu_driver_title) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_gpu_driver_title)) },
          supportingContent = { Text(stringResource(R.string.settings_gpu_driver_default, driver)) },
          modifier = Modifier.clickable(onClick = onGpuDriver),
        )
      }
    }
    SettingsGroup(panel == Panel.RESOLUTION) {
      SettingsTarget(R.string.settings_scale) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_scale)) },
          supportingContent = {
            Text(
              stringResource(R.string.settings_scale_value, scaleNumber(scale))
            )
          },
          modifier = Modifier.clickable { scaleDialog = true },
        )
      }
      SettingsTarget(R.string.settings_fxaa) {
        SwitchItem(
          title = stringResource(R.string.settings_fxaa),
          summary = stringResource(R.string.settings_fxaa_desc),
          checked = fxaa,
          onChange = { fxaa = it; prefs.fxaa = it },
        )
      }
      SettingsTarget(R.string.settings_upscale) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_upscale)) },
          supportingContent = {
            Text(
              stringResource(upscaleLabel(upscale)) + ". " + stringResource(R.string.settings_upscale_desc)
            )
          },
          modifier = Modifier.clickable { upscaleDialog = true },
        )
      }
    }
    SettingsGroup(panel == Panel.FPS) {
      SettingsTarget(R.string.settings_fps_limit) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_fps_limit)) },
          supportingContent = {
            Text(fpsLimitLabel(frameRateLimit))
          },
          modifier = Modifier.clickable { frameRateDialog = true },
        )
      }
      SettingsTarget(R.string.settings_uncap) {
        SwitchItem(
          title = stringResource(R.string.settings_uncap),
          summary = stringResource(R.string.settings_uncap_desc),
          checked = uncapped,
          onChange = { uncapped = it; prefs.uncapped = it },
        )
      }
    }
    SettingsGroup(panel == Panel.SHADERS) {
      SettingsTarget(R.string.settings_async_shaders) {
        SwitchItem(
          title = stringResource(R.string.settings_async_shaders),
          summary = stringResource(R.string.settings_async_shaders_desc),
          checked = asyncShaders,
          onChange = { asyncShaders = it; prefs.asyncShaders = it },
        )
      }
      SettingsTarget(R.string.settings_prebuild_shaders) {
        SwitchItem(
          title = stringResource(R.string.settings_prebuild_shaders),
          summary = stringResource(R.string.settings_prebuild_shaders_desc),
          checked = prebuildShaders,
          onChange = { prebuildShaders = it; prefs.prebuildShaders = it },
        )
      }
    }
    SettingsGroup(panel == Panel.COLOR) { PictureSettingsSection(prefs) }
    SettingsGroup(panel == Panel.UPDATES) {
      Section(stringResource(R.string.settings_section_updates))
      var previewUpdates by remember { mutableStateOf(Updates.includePreview(context)) }
      SwitchItem(
        title = stringResource(R.string.settings_update_preview),
        summary = stringResource(R.string.settings_update_preview_desc),
        checked = previewUpdates,
        onChange = {
          previewUpdates = it
          updateRelease = null
          Updates.setIncludePreview(context, it)
        },
      )
      SettingsTarget(R.string.settings_update_check) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_update_check)) },
          supportingContent = {
            Text(
              if (updateChecking) stringResource(R.string.settings_update_checking)
              else stringResource(R.string.settings_update_check_desc, Updates.installedVersion(context))
            )
          },
          modifier = Modifier.clickable(enabled = !updateChecking) {
            updateChecking = true
            scope.launch {
              val found = runCatching { Updates.check(context) }
              updateChecking = false
              found.onSuccess { release ->
                if (release != null) {
                  updateRelease = release
                } else {
                  snackbar.notify(scope, context.getString(R.string.update_none, Updates.installedVersion(context)))
                }
              }.onFailure {
                snackbar.notify(
                  scope, context.getString(R.string.update_check_failed, it.message ?: it.javaClass.simpleName),
                )
              }
            }
          },
        )
      }

    }
    SettingsGroup(panel == Panel.LOGS) {
      Section(stringResource(R.string.settings_section_logs))
      SettingsTarget(R.string.settings_export_logs) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.settings_export_logs)) },
          supportingContent = { Text(stringResource(R.string.settings_export_logs_desc)) },
          modifier = Modifier.clickable { pickLogsFolder.launch(null) },
        )
      }
    }
    SettingsGroup(panel == Panel.ABOUT) {
      SettingsTarget(R.string.settings_about_title) { ListItem(
        headlineContent = { Text(stringResource(R.string.settings_about_title)) },
        supportingContent = { Text(stringResource(R.string.settings_about_desc)) },
      ) }
      Section(stringResource(R.string.settings_support_title))
      ProjectSupportActions()
    }
    if (panel != Panel.HOME && panel != Panel.AUTO) ExperienceSettingsSection(category, panel = panel)
  }

  if (showBasicsHelp) androidx.compose.material3.AlertDialog(
    onDismissRequest = { showBasicsHelp = false },
    title = { Text(stringResource(R.string.ux_basics)) },
    text = { Text(stringResource(R.string.ux_basics_help)) },
    confirmButton = { androidx.compose.material3.TextButton(onClick = { showBasicsHelp = false }) {
      Text(stringResource(android.R.string.ok))
    } },
  )
  if (uiLanguageDialog) {
    ChoiceDialog(
      title = stringResource(R.string.ui_app_language),
      options = listOf("system" to stringResource(R.string.ui_language_system),
        "en" to stringResource(R.string.ui_language_en),
        "ru" to stringResource(R.string.ui_language_ru),
        "es" to stringResource(R.string.ui_language_es),
        "pt-BR" to stringResource(R.string.ui_language_pt_br)),
      current = uiLanguage,
      onPick = { uiLanguageDialog = false; uiLanguage = it; com.rfandango.haku_x.data.UiLanguage.set(context, it) },
      onDismiss = { uiLanguageDialog = false },
    )
  }
  if (frameRateDialog) {
    FrameRateLimitDialog(
      value = frameRateLimit,
      onPick = {
        val limit = requireNotNull(it)
        frameRateLimit = limit
        prefs.frameRateLimit = limit
        frameRateDialog = false
      },
      onDismiss = { frameRateDialog = false },
    )
  }
  if (replayDurationDialog) {
    ChoiceDialog(
      title = stringResource(R.string.replay_duration),
      options = ReplayBuffer.DURATIONS.map { it to replayDurationLabel(it) },
      current = replayDuration,
      onPick = { replayDuration = it; prefs.replayDuration = it; replayDurationDialog = false },
      onDismiss = { replayDurationDialog = false },
    )
  }
  if (languageDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_language),
      options = LANGUAGES.map { it to languageLabel(it) },
      current = language,
      onPick = { language = it; prefs.language = it; languageDialog = false },
      onDismiss = { languageDialog = false },
    )
  }
  updateRelease?.let { UpdateDialog(it, onDismiss = { updateRelease = null }) }
  if (clockDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_clock),
      options = listOf(false to stringResource(R.string.settings_clock_phone),
                       true to stringResource(R.string.settings_clock_set_pick)),
      current = clockOffset != null,
      onPick = { set ->
        clockDialog = false
        if (set) {
          pickClock(context, dark, System.currentTimeMillis() + (clockOffset ?: 0L)) {
            clockOffset = it - System.currentTimeMillis()
            prefs.clockOffset = clockOffset
          }
        } else {
          clockOffset = null
          prefs.clockOffset = null
        }
      },
      onDismiss = { clockDialog = false },
    )
  }
  if (formatDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_screen_format),
      options = FORMATS.map { it to stringResource(formatLabel(it)) },
      current = format,
      onPick = { format = it; prefs.screenFormat = it; formatDialog = false },
      onDismiss = { formatDialog = false },
    )
  }
  if (cableDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_av_cable),
      options = CABLES.map { it to stringResource(cableLabel(it)) },
      current = avPack,
      onPick = { avPack = it; prefs.avPack = it; cableDialog = false },
      onDismiss = { cableDialog = false },
    )
  }
  if (aspectDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_aspect),
      options = AppPrefs.ASPECTS.map { it to stringResource(aspectLabel(it)) },
      current = aspect,
      onPick = { aspect = it; prefs.aspectRatio = it; aspectDialog = false },
      onDismiss = { aspectDialog = false },
      confirmButton = {
        TextButton(onClick = {
          prefs.enableXboxWidescreen()
          aspect = prefs.aspectRatio
          format = prefs.screenFormat
          aspectDialog = false
        }) { Text(stringResource(R.string.settings_enable_xbox_widescreen)) }
      },
    )
  }
  if (upscaleDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_upscale),
      options = UPSCALERS.map { it to stringResource(upscaleLabel(it)) },
      current = upscale,
      onPick = { upscale = it; prefs.upscaleFilter = it; upscaleDialog = false },
      onDismiss = { upscaleDialog = false },
    )
  }
  if (scaleDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_scale),
      options = RenderScale.choices.map { it to scaleLabel(it) },
      current = scale,
      onPick = { scale = it; prefs.renderScale = it; scaleDialog = false },
      onDismiss = { scaleDialog = false },
    )
  }
  if (themeDialog) {
    ChoiceDialog(
      title = stringResource(R.string.settings_theme),
      options = AppTheme.choices.map { (id, label) -> id to stringResource(label) },
      current = theme,
      onPick = { AppTheme.set(context, it); themeDialog = false },
      onDismiss = { themeDialog = false },
    )
  }
  removing?.let { f ->
    ConfirmDialog(
      title = stringResource(R.string.settings_games_folder_remove),
      text = stringResource(R.string.settings_games_folder_remove_text, Storage.folderPlace(context, f)),
      confirm = stringResource(R.string.settings_games_folder_remove_confirm),
      onConfirm = {
        prefs.gamesFolders = folders - f
        folders = prefs.gamesFolders
        Storage.releasePermission(context, f)
        removing = null
      },
      onDismiss = { removing = null },
    )
  }
}

@Composable
private fun replayDurationLabel(seconds: Int): String = when {
  seconds < 60 -> stringResource(R.string.replay_duration_seconds, seconds)
  seconds % 60 == 0 -> stringResource(R.string.replay_duration_minutes, seconds / 60)
  else -> stringResource(R.string.replay_duration_minutes_seconds, seconds / 60, seconds % 60)
}

private fun themeLabel(value: String) = AppTheme.choices[value] ?: R.string.settings_theme_graphite

/** The render scales: native, then 2x to 4x. */

@Composable
internal fun fpsLimitLabel(value: Int) = if (value == 0) stringResource(R.string.settings_fps_no_limit)
  else stringResource(R.string.settings_fps_value, value)

@Composable
internal fun scaleLabel(value: Float): String = if (value == 1f) {
  stringResource(R.string.settings_scale_native)
} else {
  scaleNumber(value) + "×"
}

@Composable
private fun scaleNumber(value: Float) =
  java.text.NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).format(value)

internal val UPSCALERS = listOf(NativeCoreActivity.UPSCALE_BILINEAR, NativeCoreActivity.UPSCALE_SGSR, NativeCoreActivity.UPSCALE_FSR)
internal val FORMATS = listOf(AppPrefs.FORMAT_NORMAL, AppPrefs.FORMAT_LETTERBOX, AppPrefs.FORMAT_WIDESCREEN)
internal val CABLES = listOf(AppPrefs.AV_HDTV, AppPrefs.AV_STANDARD, AppPrefs.AV_SVIDEO)
internal val LANGUAGES = listOf(AppPrefs.LANG_AUTO) + AppPrefs.XBOX_LANGUAGES

/* Each language in its own words, as the dashboard lists them. */
private val LANGUAGE_NAMES = mapOf(
  "en" to "English",
  "ja" to "日本語",
  "de" to "Deutsch",
  "fr" to "Français",
  "es" to "Español",
  "it" to "Italiano",
  "ko" to "한국어",
  "zh" to "中文（繁體）",
  "pt" to "Português",
)

@Composable
internal fun languageLabel(value: String) =
  if (value == AppPrefs.LANG_AUTO) {
    stringResource(R.string.settings_language_auto, LANGUAGE_NAMES.getValue(AppPrefs.autoLanguage()))
  } else {
    LANGUAGE_NAMES[value] ?: value
  }

/** The console's clock: the phone's time, or the time set by hand it shows now. */
@Composable
private fun clockLabel(offset: Long?) =
  if (offset == null) {
    stringResource(R.string.settings_clock_phone)
  } else {
    val now = System.currentTimeMillis() + offset
    stringResource(
      R.string.settings_clock_set,
      DateUtils.formatDateTime(
        LocalContext.current, now,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
      ),
    )
  }

/**
 * The console's date (2001-2099), then its time, from the given moment (ms), in the phone's own
 * pickers (they fit a landscape screen), light or dark as the app is; onSet gets the moment picked.
 */
private fun pickClock(context: Context, dark: Boolean, from: Long, onSet: (Long) -> Unit) {
  val c = Calendar.getInstance().apply { timeInMillis = from }
  val style = if (dark) R.style.Theme_HakuX_Picker_Dark else R.style.Theme_HakuX_Picker
  val date = DatePickerDialog(context, style, { _, year, month, day ->
    TimePickerDialog(context, style, { _, hour, minute ->
      c.set(year, month, day, hour, minute, 0)
      c.set(Calendar.MILLISECOND, 0)
      onSet(c.timeInMillis)
    }, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
  }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH))
  date.datePicker.minDate = GregorianCalendar(2001, Calendar.JANUARY, 1).timeInMillis
  date.datePicker.maxDate = GregorianCalendar(2099, Calendar.DECEMBER, 31).timeInMillis
  date.show()
}

internal fun formatLabel(value: String) = when (value) {
  AppPrefs.FORMAT_LETTERBOX -> R.string.settings_format_letterbox
  AppPrefs.FORMAT_WIDESCREEN -> R.string.settings_format_widescreen
  else -> R.string.settings_format_normal
}

internal fun cableLabel(value: String) = when (value) {
  AppPrefs.AV_STANDARD -> R.string.settings_av_standard
  AppPrefs.AV_SVIDEO -> R.string.settings_av_svideo
  else -> R.string.settings_av_hdtv
}

internal fun upscaleLabel(value: String) = when (value) {
  NativeCoreActivity.UPSCALE_FSR -> R.string.settings_upscale_fsr
  NativeCoreActivity.UPSCALE_SGSR -> R.string.settings_upscale_sgsr
  else -> R.string.settings_upscale_bilinear
}

internal fun aspectLabel(value: String) = when (value) {
  "4:3" -> R.string.settings_aspect_4_3
  "3:2" -> R.string.settings_aspect_3_2
  "16:10" -> R.string.settings_aspect_16_10
  "16:9" -> R.string.settings_aspect_16_9
  "20:9" -> R.string.settings_aspect_20_9
  "21:9" -> R.string.settings_aspect_21_9
  "fill" -> R.string.settings_aspect_fill
  "stretch" -> R.string.settings_aspect_stretch
  else -> R.string.settings_aspect_auto
}

/** The driver in use, for the settings' GPU driver item (its version, when its package names one). */
private fun driverLabel(context: android.content.Context): String {
  GpuDriverHelper.init(context)
  val d = GpuDriverHelper.getActiveDriver() ?: return context.getString(R.string.settings_gpu_driver_system)
  val name = d.name ?: context.getString(R.string.settings_gpu_driver_custom)
  return d.driverVersion?.let { context.getString(R.string.settings_gpu_driver_active_version, name, it) } ?: name
}
