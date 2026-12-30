package com.rfandango.haku_x.ui.settings

import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.GpuDriverHelper
import com.rfandango.haku_x.NativeCoreActivity
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.PlayControls
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.GameSetting
import com.rfandango.haku_x.overlay.OverlayStore
import com.rfandango.haku_x.data.GraphicsOptions
import com.rfandango.haku_x.data.GyroscopeMode
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.data.RenderScale
import com.rfandango.haku_x.data.XboxMemory
import com.rfandango.haku_x.data.ReadTimingMode
import com.rfandango.haku_x.data.ReadTimingProfile
import com.rfandango.haku_x.data.XboxVblank
import com.rfandango.haku_x.data.PictureControl
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.Section
import com.rfandango.haku_x.ui.common.TouchProfileDialog
import com.rfandango.haku_x.ui.common.RacingGyroAction
import com.rfandango.haku_x.ui.common.RacingBindingsAction
import com.rfandango.haku_x.ui.common.RacingSteeringAction
import com.rfandango.haku_x.ui.common.labelRes
import com.rfandango.haku_x.ui.driver.GpuDriverViewModel
import com.rfandango.haku_x.ui.controllers.GamePadProfileSection
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A setting a game can override: its values (as stored) and how they read. */
private class Overridable(
  val setting: GameSetting,
  val title: Int,
  val values: List<String>,
  val global: (AppPrefs) -> String,
  val label: @Composable (String) -> String,
) {
  val compatibility get() = setting == GameSetting.RAM_MB || setting == GameSetting.READ_TIMING
}

private val ON_OFF = listOf("true", "false")
private val VBLANK_SETTINGS = setOf(GameSetting.VBLANK_50, GameSetting.VBLANK_60)

@Composable
private fun vblankLabel(value: Int) = if (value == XboxVblank.AUTO) {
  stringResource(R.string.settings_vblank_auto)
} else {
  stringResource(R.string.settings_vblank_value, value)
}

@Composable
private fun onOff(value: String) =
  stringResource(if (value == "true") R.string.game_settings_on else R.string.game_settings_off)

@Composable
private fun readTimingLabel(mode: String) = when (ReadTimingMode.configured(mode)) {
  ReadTimingMode.AUTO -> stringResource(R.string.settings_vblank_auto)
  ReadTimingMode.ON -> stringResource(R.string.game_settings_on)
  ReadTimingMode.OFF -> stringResource(R.string.game_settings_off)
}

@Composable
private fun Overridable.defaultValue(value: String, dialog: Boolean = false): String = when (setting) {
  GameSetting.RAM_MB -> stringResource(R.string.game_memory_auto, label(value))
  GameSetting.READ_TIMING -> label(value)
  else -> stringResource(if (dialog) R.string.game_settings_use_global else R.string.game_settings_global, label(value))
}

private fun Overridable.ownValue(value: String?): String? = when (setting) {
  GameSetting.RAM_MB -> XboxMemory.parse(value)?.toString()
  GameSetting.READ_TIMING -> ReadTimingMode.configured(value).overrideValue
  else -> value
}

@Composable
private fun Overridable.liveLabel(value: String?): String? = when (setting) {
  GameSetting.RAM_MB -> XboxMemory.parse(value)?.let { label(it.toString()) }
  GameSetting.READ_TIMING -> ReadTimingProfile.parse(value)?.let { onOff((it != ReadTimingProfile.NONE).toString()) }
  else -> value?.let { label(it) }
}

private fun Overridable.requestedKey() = if (setting == GameSetting.RAM_MB) "ram_requested" else "read_timing_requested"

private fun gameSettingsSections(gameKey: String): List<Pair<Int, List<Overridable>>> = listOf(
  R.string.settings_section_display to listOf(
    Overridable(GameSetting.ASPECT, R.string.settings_aspect, AppPrefs.ASPECTS, { it.aspectRatio }, { stringResource(aspectLabel(it)) }),
    Overridable(GameSetting.HORPLUS, R.string.settings_horplus, ON_OFF, { it.horPlus.toString() }, { onOff(it) }),
  ),
  R.string.settings_section_graphics to listOf(
    Overridable(GameSetting.RENDER_SCALE, R.string.settings_scale, RenderScale.choices.map(RenderScale::format),
      { RenderScale.format(it.renderScale) }, { scaleLabel(RenderScale.parse(it) ?: 1f) }),
    Overridable(GameSetting.FPS_LIMIT, R.string.settings_fps_limit, emptyList(),
      { it.frameRateLimit.toString() }, { fpsLimitLabel(it.toInt()) }),
    Overridable(GameSetting.UNCAPPED, R.string.settings_uncap, ON_OFF, { it.uncapped.toString() }, { onOff(it) }),
    Overridable(GameSetting.FXAA, R.string.settings_fxaa, ON_OFF, { it.fxaa.toString() }, { onOff(it) }),
    Overridable(GameSetting.UPSCALE, R.string.settings_upscale, UPSCALERS, { it.upscaleFilter }, { stringResource(upscaleLabel(it)) }),
    Overridable(GameSetting.ASYNC_SHADERS, R.string.settings_async_shaders, ON_OFF, { it.asyncShaders.toString() }, { onOff(it) }),
    Overridable(GameSetting.PREBUILD_SHADERS, R.string.settings_prebuild_shaders, ON_OFF, { it.prebuildShaders.toString() }, { onOff(it) }),
  ),
  R.string.game_compatibility_section to listOf(
    Overridable(GameSetting.RAM_MB, R.string.game_xbox_memory,
      XboxMemory.values.map(Int::toString),
      { XboxMemory.configured(gameKey, null).toString() },
      { stringResource(R.string.game_memory_mib, it.toInt()) }),
    Overridable(GameSetting.READ_TIMING, R.string.game_read_timing,
      ReadTimingMode.entries.mapNotNull { it.overrideValue }, { ReadTimingMode.AUTO.id }, { readTimingLabel(it) }),
  ),
  R.string.settings_section_console to listOf(
    Overridable(GameSetting.LANGUAGE, R.string.settings_language, LANGUAGES, { it.language }, { languageLabel(it) }),
  ),
  R.string.settings_section_console_video to listOf(
    Overridable(GameSetting.SCREEN_FORMAT, R.string.settings_screen_format, FORMATS, { it.screenFormat }, { stringResource(formatLabel(it)) }),
    Overridable(GameSetting.VIDEO_480P, R.string.settings_480p, ON_OFF, { it.video480p.toString() }, { onOff(it) }),
    Overridable(GameSetting.VIDEO_720P, R.string.settings_720p, ON_OFF, { it.video720p.toString() }, { onOff(it) }),
    Overridable(GameSetting.VIDEO_1080I, R.string.settings_1080i, ON_OFF, { it.video1080i.toString() }, { onOff(it) }),
    Overridable(GameSetting.PAL60, R.string.settings_pal60, ON_OFF, { it.pal60.toString() }, { onOff(it) }),
    Overridable(GameSetting.VBLANK_50, R.string.settings_vblank_50, emptyList(),
      { XboxVblank.AUTO.toString() }, { vblankLabel(XboxVblank.parse(it) ?: XboxVblank.AUTO) }),
    Overridable(GameSetting.VBLANK_60, R.string.settings_vblank_60, emptyList(),
      { XboxVblank.AUTO.toString() }, { vblankLabel(XboxVblank.parse(it) ?: XboxVblank.AUTO) }),
    Overridable(GameSetting.AV_PACK, R.string.settings_av_cable, CABLES, { it.avPack }, { stringResource(cableLabel(it)) }),
  ),
)

/** One game's settings: each follows the app's until the game overrides it. */
@Composable
fun GameSettingsScreen(
  gameKey: String,
  title: String,
  onBack: () -> Unit,
  onOpenGlobal: (() -> Unit)? = null,
  initialCategory: SettingsCategory = SettingsCategory.GRAPHICS,
  onMapGamePad: ((Int) -> Unit)? = null,
  onEditControls: () -> Unit,
) {
  val context = LocalContext.current
  val prefs = remember { AppPrefs(context) }
  val overrides = remember(gameKey) { GameOverrides(context, gameKey) }
  val sections = remember(gameKey) { gameSettingsSections(gameKey) }
  var keyboardChanged by remember(overrides) { mutableStateOf(overrides.keyboardBindings.isNotEmpty()) }
  val values = remember(gameKey) {
    mutableStateMapOf<GameSetting, String?>().apply { GameSetting.entries.forEach { put(it, overrides[it]) } }
  }
  var editing by remember { mutableStateOf<Overridable?>(null) }
  var driverChoice by remember(gameKey) { mutableStateOf(overrides.gpuDriver) }
  var resetting by remember { mutableStateOf(false) }
  var resetSection by remember { mutableStateOf<SettingsCategory?>(null) }
  var resetCompatibility by remember { mutableStateOf(false) }
  var choosingTouchProfile by remember(gameKey) { mutableStateOf(false) }
  val hasProfileChoice = TouchControlProfile.availableForGame(gameKey).size > 1
  val touchProfile = TouchControlProfile.forGame(gameKey, values[GameSetting.TOUCH_PROFILE])
  var changedOnly by remember(gameKey) { mutableStateOf(false) }
  var activeGame by remember(gameKey) { mutableStateOf(false) }
  val session by produceState<com.rfandango.haku_x.data.ActiveGameSettings.Session?>(null, gameKey) {
    val store = com.rfandango.haku_x.data.ActiveGameSettings(context)
    while (true) {
      val (active, confirmed) = withContext(Dispatchers.IO) {
        (com.rfandango.haku_x.data.CalibrationStore.activeGame(context) == gameKey) to store.read(gameKey)
      }
      activeGame = active
      value = confirmed
      kotlinx.coroutines.delay(700)
    }
  }
  var experienceRevision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
  fun category(section: Int) = when (section) {
    R.string.settings_section_display -> SettingsCategory.DISPLAY
    R.string.settings_section_graphics -> SettingsCategory.GRAPHICS
    else -> SettingsCategory.SYSTEM
  }

  SettingsLayout(
    title = stringResource(R.string.game_settings_title),
    subtitle = title,
    onBack = onBack,
    entries = sections.flatMap { (section, items) -> items.map { item ->
      val aliases = when (item.setting) {
        GameSetting.RAM_MB -> "RAM 64 128 memory память"
        GameSetting.READ_TIMING -> "I/O timing reading loading чтение загрузка"
        else -> GlobalSettingsIndex.firstOrNull { it.title == item.title }?.aliases.orEmpty()
      }
      SettingsEntry(item.title, category(section), aliases)
    } } + listOf(
      SettingsEntry(R.string.game_light_gun, SettingsCategory.CONTROLS,
        "light gun touchscreen aim reticle прицел оружие световой пистолет", R.string.ux_gun_search_path),
      replayCommandEntry,
      keyboardSettingsEntry,
      SettingsEntry(R.string.game_gyro_mode, SettingsCategory.CONTROLS, "gyro motion tilt steering aiming"),
      SettingsEntry(R.string.game_gyro_sensitivity, SettingsCategory.CONTROLS),
      SettingsEntry(R.string.game_settings_edit_layout, SettingsCategory.CONTROLS, "on-screen controls layout edit overlay"),
    ) + listOfNotNull(onMapGamePad?.let {
      SettingsEntry(R.string.game_pad_profiles, SettingsCategory.CONTROLS, "gamepad mapping контроллер геймпад кнопки")
    }) + (if (hasProfileChoice) listOf(SettingsEntry(R.string.game_touch_profile, SettingsCategory.CONTROLS,
      "shooter racing swipe look camera fire wheel pedals шутер гонки руль педали")) else emptyList()) +
      TouchLookIndex + GlobalSettingsIndex.filter { it.title in listOf(R.string.extra_profile, R.string.settings_gpu_driver_title) ||
      it.title in PictureControl.entries.map { pictureLabel(it) } } +
      SettingsEntry(R.string.tr_dict, SettingsCategory.TRANSLATION, "dictionary corrections словарь исправления") +
      ExperienceIndex.filter { it.category != SettingsCategory.CONTROLS || it.title == R.string.bf_input_latency ||
        it.title == R.string.exp_hotkeys || it.panel() == Panel.MENU_BUTTON }.map {
        if (it.category == SettingsCategory.APP) it.copy(category = SettingsCategory.GRAPHICS) else it
      },
    categories = gameSettingsCategories,
    initialCategory = initialCategory,
    gameKey = gameKey,
    overrides = buildSet {
      for ((_, items) in sections) for (item in items) {
        if (item.ownValue(values[item.setting]) != null) add(item.title)
      }
      for (control in PictureControl.entries) if (values[control.setting] != null) add(pictureLabel(control))
      if (driverChoice != null) add(R.string.settings_gpu_driver_title)
      if (values[GameSetting.TOUCH_PROFILE] != null) add(R.string.game_touch_profile)
      if (keyboardChanged) add(R.string.keyboard_controls_title)
    },
    searchValue = { id ->
      val item = sections.asSequence().flatMap { it.second.asSequence() }.firstOrNull { it.title == id }
      if (item != null) {
        val own = item.ownValue(values[item.setting])
        if (item.compatibility && own == null) item.defaultValue(item.global(prefs)) else item.label(own ?: item.global(prefs))
      } else when (id) {
        R.string.settings_gpu_driver_title -> gameDriverName(driverChoice)
        R.string.game_touch_profile -> stringResource(touchProfile.labelRes)
        R.string.game_light_gun -> onOff(values[GameSetting.TOUCH_LIGHT_GUN] ?: "false")
        R.string.game_gyro_mode -> stringResource(gyroscopeModeLabel(overrides.gyroscopeMode))
        R.string.game_gyro_sensitivity -> "${overrides.gyroscopeSensitivity}%"
        else -> PictureControl.entries.firstOrNull { pictureLabel(it) == id }?.let { control ->
          "${values[control.setting] ?: prefs.picture(control)}%"
        }
      }
    },
    scopeLabel = stringResource(R.string.ui_scope_game),
    otherScopeLabel = stringResource(R.string.ui_scope_global), onOtherScope = onOpenGlobal,
    actions = {
      RestartGameAction(gameKey)
      TextButton(
        onClick = { resetting = true },
        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = androidx.compose.material3.MaterialTheme.colorScheme.error),
      ) { Text(stringResource(R.string.game_settings_reset)) }
    },
    showBasics = changedOnly,
    onShowBasics = { changedOnly = it },
    basics = {
      val experience = remember { com.rfandango.haku_x.data.ExperienceStore(context) }
      val ownExperience = remember(experienceRevision) { experience.own(gameKey) }
      val sharedExperience = remember(experienceRevision) { experience.effective() }
      val options = sections.flatMap { it.second }
      val ownValues = values.mapNotNull { (field, stored) ->
        val item = options.firstOrNull { it.setting == field }
        val value = if (item != null) item.ownValue(stored) else stored
        value?.let { field to it }
      }
      val gyroMode = overrides.gyroscopeMode
      val gyroSensitivity = overrides.gyroscopeSensitivity
      Section(stringResource(R.string.ux_overrides))
      if (!activeGame) Hint(stringResource(R.string.settings_applies_next_start))
      if (ownValues.isEmpty() && driverChoice == null && ownExperience.isEmpty() &&
          gyroMode == GyroscopeMode.OFF && gyroSensitivity == 100) Hint(stringResource(R.string.ux_overrides_empty))

      driverChoice?.let { chosen ->
        GpuDriverHelper.init(context)
        val selectedDriver = GpuDriverHelper.getGameDriver(chosen)
        val useSystem = stringResource(R.string.settings_gpu_driver_system)
        val shown = if (chosen == GpuDriverHelper.SYSTEM_DRIVER) useSystem else selectedDriver?.name ?: chosen
        val shared = GpuDriverHelper.getActiveDriver()?.name ?: useSystem
        val live = session?.driver
        val selectedLibrary = selectedDriver?.libraryName ?: GpuDriverHelper.SYSTEM_DRIVER.takeIf { chosen == it }
        OverrideSummary(stringResource(R.string.settings_gpu_driver_title), shown, shared,
          live?.let { if (it == GpuDriverHelper.SYSTEM_DRIVER) useSystem else if (it == selectedLibrary) shown else it },
          live != null && selectedLibrary != live)
      }
      for ((field, chosen) in ownValues) {
        val item = options.firstOrNull { it.setting == field }
        val control = PictureControl.entries.firstOrNull { it.setting == field }
        val live = session?.values?.get(field.key)
        if (item != null) {
          val automatic = session?.automatic == true &&
            field in setOf(GameSetting.RENDER_SCALE, GameSetting.FPS_LIMIT, GameSetting.FXAA, GameSetting.UPSCALE)
          val pending = if (item.compatibility) {
            val requested = session?.values?.get(item.requestedKey())
            requested != null && (requested != chosen || (field == GameSetting.RAM_MB && live != null && live != chosen))
          } else live != null && live != chosen
          val default = item.global(prefs)
          OverrideSummary(stringResource(item.title), item.label(chosen),
            if (item.compatibility) item.defaultValue(default) else item.label(default),
            item.liveLabel(live), pending, automatic, if (item.compatibility) null else R.string.game_settings_global)
        } else if (control != null) {
          OverrideSummary(stringResource(pictureLabel(control)), "$chosen%", "${prefs.picture(control)}%",
            live?.let { "$it%" }, live != null && live != chosen)
        } else if (field == GameSetting.TOUCH_LIGHT_GUN) {
          OverrideSummary(stringResource(R.string.game_light_gun), onOff(chosen), onOff("false"),
            live?.let { onOff(it) }, live != null && live != chosen)
        } else if (field == GameSetting.TOUCH_PROFILE && hasProfileChoice) {
          val active = live?.let { TouchControlProfile.forGame(gameKey, it) }
          OverrideSummary(stringResource(R.string.game_touch_profile), stringResource(touchProfile.labelRes),
            stringResource(R.string.game_touch_classic), active?.let { stringResource(it.labelRes) },
            active != null && active != touchProfile)
        } else if (field == GameSetting.RACING_GYRO) {
          OverrideSummary(stringResource(R.string.game_racing_gyro), onOff(chosen), onOff("false"),
            live?.let { onOff(it) }, live != null && live != chosen)
        } else if (field == GameSetting.RACING_STEERING) {
          val active = live?.let { RacingSteering.fromId(it) }
          OverrideSummary(stringResource(R.string.game_racing_steering), stringResource(RacingSteering.fromId(chosen).labelRes),
            stringResource(R.string.game_racing_wheel), active?.let { stringResource(it.labelRes) },
            live != null && live != chosen)
        }
      }
      if (gyroMode != GyroscopeMode.OFF) OverrideSummary(
        stringResource(R.string.game_gyro_mode), stringResource(gyroscopeModeLabel(gyroMode)),
        stringResource(gyroscopeModeLabel(GyroscopeMode.OFF)), null, false,
      )
      if (gyroSensitivity != 100) OverrideSummary(
        stringResource(R.string.game_gyro_sensitivity), "$gyroSensitivity%", "100%", null, false,
      )
      for ((setting, choice) in ownExperience) OverrideSummary(
        stringResource(experienceLabel(setting)), experienceValue(setting, choice),
        experienceValue(setting, sharedExperience[setting]), null, false,
      )
    },
  ) { selected, panel ->
    if (panel == Panel.AUTO) androidx.compose.runtime.key(experienceRevision) {
      ExperienceSettingsSection(selected, gameKey, panel, autoOnly = true)
    }
    if (panel == Panel.FPS) Hint(stringResource(R.string.game_restart_fps_hint))
    if (panel == Panel.KEYBOARD) androidx.compose.runtime.key(experienceRevision) {
      KeyboardSettings(overrides) { keyboardChanged = it }
    }
    SettingsGroup(panel == Panel.PAD) {
      if (onMapGamePad != null) androidx.compose.runtime.key(experienceRevision) {
        GamePadProfileSection(overrides, onMapGamePad)
      }
    }
    SettingsGroup(panel == Panel.TOUCH) {
      if (hasProfileChoice) {
        val focus = remember { FocusRequester() }
        SettingsTarget(R.string.game_touch_profile, focus) {
          ListItem(
            headlineContent = { Text(stringResource(R.string.game_touch_profile)) },
            supportingContent = { Text(stringResource(touchProfile.labelRes)) },
            modifier = Modifier.settingsActionFocus(focus) { choosingTouchProfile = true }
              .clickable { choosingTouchProfile = true },
          )
        }
        if (TouchControlProfile.supportsShooter(gameKey)) Hint(stringResource(R.string.game_touch_shooter_hint))
      }
      if (touchProfile == TouchControlProfile.RACING) {
        RacingSteeringAction(RacingSteering.fromId(values[GameSetting.RACING_STEERING])) { mode ->
          if (overrides.saveRacingSteering(mode)) values[GameSetting.RACING_STEERING] = mode.id
          else android.widget.Toast.makeText(context, R.string.extra_save_failed, android.widget.Toast.LENGTH_LONG).show()
        }
        RacingGyroAction(values[GameSetting.RACING_GYRO] == "true") { enabled ->
          if (overrides.saveRacingGyro(enabled)) values[GameSetting.RACING_GYRO] = enabled.toString()
          else android.widget.Toast.makeText(context, R.string.extra_save_failed, android.widget.Toast.LENGTH_LONG).show()
        }
        RacingBindingsAction(overrides) { values[GameSetting.RACING_BINDINGS] = it.encode().ifEmpty { null } }
      }
      val gunFocus = remember { FocusRequester() }
      SettingsTarget(R.string.game_light_gun, gunFocus) {
        val enabled = values[GameSetting.TOUCH_LIGHT_GUN] == "true"
        val updateGun: (Boolean) -> Unit = { value ->
          overrides[GameSetting.TOUCH_LIGHT_GUN] = value.toString()
          values[GameSetting.TOUCH_LIGHT_GUN] = value.toString()
        }
        ListItem(
          headlineContent = { Text(stringResource(R.string.game_light_gun)) },
          supportingContent = { Text(stringResource(R.string.game_light_gun_description)) },
          trailingContent = {
            androidx.compose.material3.Switch(enabled, onCheckedChange = null)
          },
          modifier = Modifier.settingsActionFocus(gunFocus) { updateGun(!enabled) }
            .toggleable(enabled, role = Role.Switch, onValueChange = updateGun),
        )
      }
      // this game's own layout of the on-screen controls, and its swipe to look, custom buttons and the rest
      var ownLayout by remember(gameKey, touchProfile) { mutableStateOf(OverlayStore.hasOwn(context, touchProfile, gameKey)) }
      SettingsTarget(R.string.game_settings_edit_layout) {
        ListItem(
          headlineContent = { Text(stringResource(R.string.game_settings_edit_layout)) },
          supportingContent = {
            Text(stringResource(if (ownLayout) R.string.game_settings_layout_own else R.string.game_settings_layout_app))
          },
          modifier = Modifier.clickable(onClick = onEditControls),
        )
      }
      if (ownLayout) {
        SettingsTarget(R.string.overlay_menu_app_layout) {
          ListItem(
            headlineContent = { Text(stringResource(R.string.overlay_menu_app_layout)) },
            modifier = Modifier.clickable {
              OverlayStore.reset(context, touchProfile, gameKey)
              ownLayout = false
            },
          )
        }
      }
      TouchLookSettings(gameKey)
    }
    SettingsGroup(panel == Panel.GYRO) {
      androidx.compose.runtime.key(gameKey, experienceRevision) { GameGyroscopeRows(overrides) }
    }
    if (panel == Panel.KEYS || panel == Panel.MENU_BUTTON) {
      ExperienceSettingsSection(SettingsCategory.CONTROLS, gameKey, panel)
    }
    SettingsGroup(panel == Panel.DRIVER) {
      SettingsTarget(R.string.settings_gpu_driver_title) {
        GameDriverRow(driverChoice, session?.driver) { choice ->
          overrides.gpuDriver = choice
          driverChoice = choice
        }
      }
    }
    if (panel == Panel.HOME) {
      val measured=remember(gameKey) { com.rfandango.haku_x.data.CalibrationStore(context).measured(gameKey) }
      if(measured!=null) androidx.compose.material3.TextButton(onClick={
        overrides.applyMeasured(measured.options)
        GameSetting.entries.forEach { values[it]=overrides[it] }
      }) { Text(stringResource(R.string.recommended327)+" · ${measured.options.scale}× · ${measured.options.fpsLimit} FPS") }
      GraphicsProfileRow(GraphicsOptions(
        RenderScale.parse(values[GameSetting.RENDER_SCALE]) ?: prefs.renderScale,
        values[GameSetting.FXAA]?.toBooleanStrictOrNull() ?: prefs.fxaa,
        values[GameSetting.UPSCALE] ?: prefs.upscaleFilter,
        values[GameSetting.FPS_LIMIT]?.toIntOrNull() ?: prefs.frameRateLimit,
      )) { profile ->
        overrides.applyGraphicsProfile(profile)
        GameSetting.entries.forEach { values[it] = overrides[it] }
      }
    }
    for ((section, allItems) in sections) {
      val items = allItems.filter { panelFor(category(section), it.title) == panel }
      SettingsGroup(selected == category(section) && items.isNotEmpty()) {
        for (item in items) {
          val own = item.ownValue(values[item.setting])
          SettingsTarget(item.title) {
            ListItem(
              headlineContent = { Text(stringResource(item.title)) },
              supportingContent = {
                val chosen = own ?: item.global(prefs)
                val live = session?.values?.get(item.setting.key)
                val description = when {
                  own == null && item.setting !in VBLANK_SETTINGS -> item.defaultValue(chosen)
                  item.compatibility || item.setting in VBLANK_SETTINGS -> item.label(chosen)
                  else -> stringResource(R.string.game_settings_this_game, item.label(chosen))
                }
                androidx.compose.foundation.layout.Column {
                  Text(description, color = if (own != null) androidx.compose.material3.MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Unspecified)
                  if (item.compatibility) {
                    if (activeGame || session != null) {
                      val applied = item.liveLabel(live)
                      if (applied == null) Text(stringResource(R.string.game_compatibility_unconfirmed))
                      else Text(stringResource(R.string.ux_value_live, applied))
                      val requested = session?.values?.get(item.requestedKey())
                      if (requested != null && requested != (own ?: "auto")) {
                        Text(stringResource(R.string.ux_value_next, description))
                      } else if (item.setting == GameSetting.RAM_MB && applied != null && live != chosen) {
                        if (session?.values?.get("ram_source") == "savestate") {
                          Text(stringResource(R.string.game_memory_savestate))
                        }
                        Text(stringResource(R.string.ux_value_next, description))
                      }
                    }
                  } else if (live != null && live != chosen) {
                    Text(stringResource(R.string.ux_value_live, item.label(live)))
                    Text(stringResource(R.string.ux_value_next, item.label(chosen)))
                  }
                }
              },
              modifier = Modifier.clickable { editing = item },
            )
          }
          if (item.setting == GameSetting.HORPLUS) Hint(stringResource(R.string.settings_horplus_desc))
          if (item.setting == GameSetting.RAM_MB) Hint(stringResource(R.string.game_compatibility_ram_hint))
          if (item.setting == GameSetting.READ_TIMING) Hint(stringResource(R.string.game_compatibility_read_hint))
        }
        if (section == R.string.game_compatibility_section) {
          TextButton(onClick = { resetCompatibility = true }) { Text(stringResource(R.string.game_compatibility_reset)) }
        }
      }
    }
    SettingsGroup(panel == Panel.COLOR) {
      PictureSettingsSection(prefs, game = true, values = values) { setting, value ->
        overrides[setting] = value; values[setting] = value
      }
    }
    if (selected != SettingsCategory.CONTROLS && panel != Panel.HOME && panel != Panel.AUTO) {
      androidx.compose.runtime.key(experienceRevision) { ExperienceSettingsSection(selected, gameKey, panel) }
    }
    if (panel == Panel.HOME && selected != SettingsCategory.GRAPHICS) Hint(stringResource(R.string.game_settings_desc))
    if (panel == selected.startPanel) TextButton(onClick = { resetSection = selected }) { Text(stringResource(R.string.interface_reset_section)) }
  }

  if (resetCompatibility) ConfirmDialog(
    stringResource(R.string.game_compatibility_reset),
    stringResource(R.string.game_compatibility_reset_desc),
    stringResource(R.string.game_settings_reset),
    onConfirm = {
      val fields = listOf(GameSetting.RAM_MB, GameSetting.READ_TIMING)
      if (overrides.clearSection(fields, driver = false, controls = false)) {
        fields.forEach { values[it] = null }
        resetCompatibility = false
      } else {
        android.widget.Toast.makeText(context, R.string.extra_save_failed, android.widget.Toast.LENGTH_LONG).show()
      }
    },
    onDismiss = { resetCompatibility = false },
  )

  resetSection?.let { section ->
    ConfirmDialog(stringResource(R.string.interface_reset_section), stringResource(section.label),
      stringResource(R.string.game_settings_reset), onConfirm = {
        val keys = sections.filter { category(it.first) == section }.flatMap { (_, items) -> items.map { it.setting } } + when (section) {
          SettingsCategory.DISPLAY -> PictureControl.entries.map { it.setting }
          SettingsCategory.CONTROLS -> listOf(GameSetting.TOUCH_LIGHT_GUN, GameSetting.TOUCH_PROFILE,
            GameSetting.RACING_GYRO, GameSetting.RACING_STEERING, GameSetting.RACING_BINDINGS)
          else -> emptyList()
        }
        overrides.clearSection(keys, driver = section == SettingsCategory.GRAPHICS, controls = section == SettingsCategory.CONTROLS)
        if (section == SettingsCategory.CONTROLS) {
          overrides.padProfiles = com.rfandango.haku_x.data.GamePadProfiles()
          keyboardChanged = overrides.keyboardBindings.isNotEmpty()
        }
        keys.forEach { values[it] = overrides[it] }
        if (section == SettingsCategory.GRAPHICS) driverChoice = overrides.gpuDriver
        val experience = com.rfandango.haku_x.data.ExperienceStore(context)
        val fields = experience.own(gameKey).keys.filter { experienceCategory(it) == section }
        if (fields.isNotEmpty()) experience.setAll(fields.associateWith { null }, gameKey)
        experienceRevision++
        resetSection = null
      }, onDismiss = { resetSection = null })
  }
  if (resetting) ConfirmDialog(
    title = stringResource(R.string.ui_reset_game_title), text = stringResource(R.string.ui_reset_game_desc),
    confirm = stringResource(R.string.game_settings_reset),
    onConfirm = { overrides.clear(); com.rfandango.haku_x.data.ExperienceStore(context).clear(gameKey)
      keyboardChanged = overrides.keyboardBindings.isNotEmpty()
      experienceRevision++; GameSetting.entries.forEach { values[it] = null }; driverChoice = null; resetting = false },
    onDismiss = { resetting = false },
  )

  if (choosingTouchProfile) TouchProfileDialog(
    game = gameKey,
    current = touchProfile,
    onPick = { profile ->
      if (overrides.saveTouchProfile(profile)) {
        values[GameSetting.TOUCH_PROFILE] = profile.id
        choosingTouchProfile = false
      } else {
        android.widget.Toast.makeText(context, R.string.extra_save_failed, android.widget.Toast.LENGTH_LONG).show()
      }
    },
    onDismiss = { choosingTouchProfile = false },
  )

  editing?.let { item ->
    val title = stringResource(item.title)
    val save: (String?) -> Unit = { value ->
      if (!item.compatibility || overrides.saveCompatibility(item.setting, value)) {
        if (!item.compatibility) overrides[item.setting] = value
        values[item.setting] = value
        editing = null
      } else {
        android.widget.Toast.makeText(context, R.string.extra_save_failed, android.widget.Toast.LENGTH_LONG).show()
      }
    }
    if (item.setting == GameSetting.FPS_LIMIT) {
      val global = prefs.frameRateLimit
      FrameRateLimitDialog(
        value = values[item.setting]?.toIntOrNull() ?: global,
        inherited = global,
        onPick = { save(it?.toString()) },
        onDismiss = { editing = null },
      )
    } else if (item.setting in VBLANK_SETTINGS) {
      val original = XboxVblank.parse(values[item.setting]) ?: XboxVblank.AUTO
      val nominal = if (item.setting == GameSetting.VBLANK_50) 50 else 60
      var draft by remember(item.setting) { mutableIntStateOf(if (original == XboxVblank.AUTO) nominal else original) }
      AlertDialog(
        title = { Text(title) },
        text = {
          Column {
            Text(stringResource(R.string.settings_vblank_desc))
            IntSettingSlider(stringResource(R.string.settings_vblank_manual), draft, XboxVblank.manualRange,
              { context.getString(R.string.settings_vblank_value, it) }) { draft = it }
            TextButton(onClick = { save(null) }) { Text(stringResource(R.string.settings_vblank_auto)) }
          }
        },
        confirmButton = { TextButton(onClick = { save(draft.toString()) }) { Text(stringResource(R.string.overlay_editor_done)) } },
        dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.overlay_editor_cancel)) } },
        onDismissRequest = { editing = null },
      )
    } else {
      ChoiceDialog(
        title = title,
        options = listOf(null to item.defaultValue(item.global(prefs), dialog = true)) + item.values.map { it to item.label(it) },
        current = item.ownValue(values[item.setting]),
        onPick = save,
        onDismiss = { editing = null },
        confirmButton = {
          if (item.setting == GameSetting.ASPECT) {
            TextButton(onClick = {
              if (overrides.enableXboxWidescreen()) {
                values[GameSetting.ASPECT] = NativeCoreActivity.ASPECT_AUTO
                values[GameSetting.SCREEN_FORMAT] = AppPrefs.FORMAT_WIDESCREEN
                editing = null
              } else {
                android.widget.Toast.makeText(context, R.string.extra_save_failed, android.widget.Toast.LENGTH_LONG).show()
              }
            }) { Text(stringResource(R.string.settings_enable_xbox_widescreen)) }
          }
        },
      )
    }
  }
}

@Composable
private fun experienceValue(setting: com.rfandango.haku_x.data.ExperienceSetting, value: Int) =
  when {
    setting == ExperienceSetting.MENU_MODE -> stringResource(menuModes[value])
    setting == ExperienceSetting.MENU_TIMEOUT -> menuTimeoutLabel(value)
    setting == ExperienceSetting.MENU_SIZE || setting == ExperienceSetting.MENU_OPACITY -> "$value%"
    setting in PlayControls.equalizer -> (if(value>0) "+" else "") + value + " " + stringResource(R.string.bf_unit)
    setting in captionChoices -> stringResource(captionChoices.getValue(setting)[value])
    setting == ExperienceSetting.SUBTITLE_INTERVAL -> scanIntervalLabel(value)
    setting == ExperienceSetting.SUBTITLE_REGION -> stringResource(subtitleRegions[value])
    setting == ExperienceSetting.OCR_SOURCE -> stringResource(translationLabels[value])
    setting == ExperienceSetting.INPUT_LATENCY -> stringResource(latencyLabels[value])
    setting.minimum == 0 && setting.maximum == 1 -> onOff((value != 0).toString())
    else -> value.toString()
  }

@Composable
private fun OverrideSummary(
  title: String, chosen: String, global: String, live: String?, pending: Boolean, automatic: Boolean = false,
  defaultLabel: Int? = R.string.game_settings_global,
) {
  ListItem(headlineContent = { Text(title) }, supportingContent = {
    androidx.compose.foundation.layout.Column {
      Text(if (defaultLabel == null) global else stringResource(defaultLabel, global))
      Text(stringResource(R.string.ux_value_chosen, chosen), color = MaterialTheme.colorScheme.primary)
      if (live != null) Text(stringResource(R.string.ux_value_live, live))
      if (automatic && live != null) Text(stringResource(R.string.ux_auto_source, live))
      if (pending && !automatic) Text(stringResource(R.string.ux_value_next, chosen))
    }
  })
}

private fun gyroscopeModeLabel(mode: GyroscopeMode) = when (mode) {
  GyroscopeMode.OFF -> R.string.game_settings_off
  GyroscopeMode.STEERING -> R.string.game_gyro_steering
  GyroscopeMode.AIMING -> R.string.game_gyro_aiming
}

@Composable
private fun GameGyroscopeRows(overrides: GameOverrides) {
  val context = LocalContext.current
  val available = remember(context) {
    context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
  }
  var mode by remember { mutableStateOf(overrides.gyroscopeMode) }
  var sensitivity by remember { mutableStateOf(overrides.gyroscopeSensitivity) }
  var choosingMode by remember { mutableStateOf(false) }
  var choosingSensitivity by remember { mutableStateOf(false) }

  SettingsTarget(R.string.game_gyro_mode) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.game_gyro_mode)) },
      supportingContent = { Text(stringResource(if (available) gyroscopeModeLabel(mode) else R.string.game_gyro_unavailable)) },
      modifier = Modifier.clickable(enabled = available) { choosingMode = true },
    )
  }
  SettingsTarget(R.string.game_gyro_sensitivity) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.game_gyro_sensitivity)) },
      supportingContent = { Text(stringResource(R.string.game_gyro_percent, sensitivity)) },
      modifier = Modifier.clickable(enabled = available && mode != GyroscopeMode.OFF) { choosingSensitivity = true },
    )
  }
  if (available) Hint(stringResource(R.string.game_gyro_restart))

  if (choosingMode) ChoiceDialog(
    title = stringResource(R.string.game_gyro_mode),
    options = GyroscopeMode.entries.map { it to stringResource(gyroscopeModeLabel(it)) },
    current = mode,
    onPick = { overrides.gyroscopeMode = it; mode = it; choosingMode = false },
    onDismiss = { choosingMode = false },
  )
  if (choosingSensitivity) ChoiceDialog(
    title = stringResource(R.string.game_gyro_sensitivity),
    options = GameOverrides.GYROSCOPE_SENSITIVITIES.map { it to stringResource(R.string.game_gyro_percent, it) },
    current = sensitivity,
    onPick = { overrides.gyroscopeSensitivity = it; sensitivity = it; choosingSensitivity = false },
    onDismiss = { choosingSensitivity = false },
  )
}

@Composable
private fun gameDriverName(current: String?): String {
  val system = stringResource(R.string.settings_gpu_driver_system)
  return when (current) {
    null -> GpuDriverHelper.getActiveDriver()?.name ?: system
    GpuDriverHelper.SYSTEM_DRIVER -> system
    else -> GpuDriverHelper.getGameDriver(current)?.name ?: current
  }
}

private data class GameDriverChoices(val global: String?, val packages: Map<String, String>)

@Composable
private fun GameDriverRow(current: String?, active: String?, onPick: (String?) -> Unit) {
  val context = LocalContext.current
  val choices by produceState<GameDriverChoices?>(null, context) {
    value = withContext(Dispatchers.IO) {
      val packages = GpuDriverHelper.getAvailableDrivers()
        .filter(GpuDriverHelper::canLoadDriver)
        .mapNotNull { driver ->
          val file = driver.path?.let(::File) ?: return@mapNotNull null
          val label = GpuDriverViewModel.label(driver)
          val version = driver.driverVersion?.takeUnless { it in label }
          GpuDriverHelper.packageId(file) to if (version == null) label else "$label ($version)"
        }.toMap()
      GameDriverChoices(GpuDriverHelper.getInstalledDriverName(), packages)
    }
  }
  var picking by remember { mutableStateOf(false) }
  val system = stringResource(R.string.settings_gpu_driver_system)
  val global = choices?.global ?: system
  val selected = if (current == GpuDriverHelper.SYSTEM_DRIVER) system else current?.let { choices?.packages?.get(it) }
  ListItem(
    headlineContent = { Text(stringResource(R.string.settings_gpu_driver_title)) },
    supportingContent = {
      if (choices != null) {
        androidx.compose.foundation.layout.Column {
          Text(when {
            current == null -> stringResource(R.string.game_settings_global, global)
            selected != null -> stringResource(R.string.game_settings_this_game, selected)
            else -> stringResource(R.string.game_settings_gpu_driver_unavailable, current)
          })
          val configured = if (current == null) GpuDriverHelper.getActiveDriver()?.libraryName ?: GpuDriverHelper.SYSTEM_DRIVER
            else if (current == GpuDriverHelper.SYSTEM_DRIVER) current
            else GpuDriverHelper.getGameDriver(current)?.libraryName
          if (active != null && active != configured) {
            Text(stringResource(R.string.ux_value_live, if (active == GpuDriverHelper.SYSTEM_DRIVER) system else active))
            Text(stringResource(R.string.ux_value_next, selected ?: global))
          }
        }
      }
    },
    modifier = Modifier.clickable(enabled = choices != null) { picking = true },
  )
  if (picking) {
    ChoiceDialog(
      title = stringResource(R.string.settings_gpu_driver_title),
      options = listOf<Pair<String?, String>>(
        null to stringResource(R.string.game_settings_use_global, global),
        GpuDriverHelper.SYSTEM_DRIVER to system,
      ) + choices?.packages.orEmpty().map { (id, label) -> id to label },
      current = current,
      onPick = { choice -> onPick(choice); picking = false },
      onDismiss = { picking = false },
    )
  }
}
