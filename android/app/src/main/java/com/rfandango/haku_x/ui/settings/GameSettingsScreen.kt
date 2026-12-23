package com.rfandango.haku_x.ui.settings

import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.GpuDriverHelper
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.GameSetting
import com.rfandango.haku_x.overlay.OverlayStore
import com.rfandango.haku_x.data.GraphicsOptions
import com.rfandango.haku_x.data.GyroscopeMode
import com.rfandango.haku_x.data.RenderScale
import com.rfandango.haku_x.data.PictureControl
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.Section
import com.rfandango.haku_x.ui.driver.GpuDriverViewModel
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
)

private val ON_OFF = listOf("true", "false")

@Composable
private fun onOff(value: String) =
  stringResource(if (value == "true") R.string.game_settings_on else R.string.game_settings_off)

private val SECTIONS: List<Pair<Int, List<Overridable>>> = listOf(
  R.string.settings_section_display to listOf(
    Overridable(GameSetting.FPS_LIMIT, R.string.settings_fps_limit, FRAME_LIMITS.map { it.toString() },
      { it.frameRateLimit.toString() }, { fpsLimitLabel(it.toInt()) }),
    Overridable(GameSetting.UNCAPPED, R.string.settings_uncap, ON_OFF, { it.uncapped.toString() }, { onOff(it) }),
    Overridable(GameSetting.ASPECT, R.string.settings_aspect, AppPrefs.ASPECTS, { it.aspectRatio }, { stringResource(aspectLabel(it)) }),
    Overridable(GameSetting.HORPLUS, R.string.settings_horplus, ON_OFF, { it.horPlus.toString() }, { onOff(it) }),
  ),
  R.string.settings_section_graphics to listOf(
    Overridable(GameSetting.RENDER_SCALE, R.string.settings_scale, RenderScale.choices.map(RenderScale::format),
      { RenderScale.format(it.renderScale) }, { scaleLabel(RenderScale.parse(it) ?: 1f) }),
    Overridable(GameSetting.FXAA, R.string.settings_fxaa, ON_OFF, { it.fxaa.toString() }, { onOff(it) }),
    Overridable(GameSetting.UPSCALE, R.string.settings_upscale, UPSCALERS, { it.upscaleFilter }, { stringResource(upscaleLabel(it)) }),
    Overridable(GameSetting.ASYNC_SHADERS, R.string.settings_async_shaders, ON_OFF, { it.asyncShaders.toString() }, { onOff(it) }),
    Overridable(GameSetting.PREBUILD_SHADERS, R.string.settings_prebuild_shaders, ON_OFF, { it.prebuildShaders.toString() }, { onOff(it) }),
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
    Overridable(GameSetting.AV_PACK, R.string.settings_av_cable, CABLES, { it.avPack }, { stringResource(cableLabel(it)) }),
  ),
)

/** One game's settings: each follows the app's until the game overrides it. */
@Composable
fun GameSettingsScreen(
  gameKey: String,
  title: String,
  onBack: () -> Unit,
  onEditControls: () -> Unit,
  onOpenGlobal: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  val prefs = remember { AppPrefs(context) }
  val overrides = remember(gameKey) { GameOverrides(context, gameKey) }
  val values = remember(gameKey) {
    mutableStateMapOf<GameSetting, String?>().apply { GameSetting.entries.forEach { put(it, overrides[it]) } }
  }
  var editing by remember { mutableStateOf<Overridable?>(null) }
  var driverChoice by remember(gameKey) { mutableStateOf(overrides.gpuDriver) }
  var resetting by remember { mutableStateOf(false) }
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
    entries = SECTIONS.flatMap { (section, items) -> items.map { item ->
      SettingsEntry(item.title, category(section), GlobalSettingsIndex.firstOrNull { it.title == item.title }?.aliases.orEmpty())
    } } + listOf(
      SettingsEntry(R.string.game_light_gun, SettingsCategory.CONTROLS, "light gun touchscreen"),
      SettingsEntry(R.string.game_gyro_mode, SettingsCategory.CONTROLS, "gyro motion tilt steering aiming"),
      SettingsEntry(R.string.game_gyro_sensitivity, SettingsCategory.CONTROLS),
      SettingsEntry(R.string.game_settings_edit_layout, SettingsCategory.CONTROLS, "on-screen controls layout edit overlay"),
    ) + TouchLookIndex + GlobalSettingsIndex.filter { it.title in listOf(R.string.extra_profile, R.string.settings_gpu_driver_title) ||
      it.title in PictureControl.entries.map { pictureLabel(it) } } +
      ExperienceIndex.filter { it.category != SettingsCategory.CONTROLS }.map {
        if (it.category == SettingsCategory.APP) it.copy(category = SettingsCategory.GRAPHICS) else it
      },
    categories = listOf(SettingsCategory.GRAPHICS, SettingsCategory.DISPLAY, SettingsCategory.CONTROLS,
      SettingsCategory.AUDIO, SettingsCategory.SYSTEM, SettingsCategory.GAMES),
    scopeLabel = stringResource(R.string.ui_scope_game),
    otherScopeLabel = stringResource(R.string.ui_scope_global), onOtherScope = onOpenGlobal,
    actions = {
      RestartGameAction(gameKey)
      TextButton(
        onClick = { resetting = true },
        enabled = true,
      ) { Text(stringResource(R.string.game_settings_reset)) }
    },
  ) { selected ->
    if (selected == SettingsCategory.GRAPHICS) androidx.compose.runtime.key(experienceRevision) {
      ExperienceSettingsSection(selected, gameKey, autoOnly = true)
    }
    Hint(stringResource(R.string.game_settings_desc))
    if (selected == SettingsCategory.GRAPHICS) Hint(stringResource(R.string.game_restart_graphics_hint))
    if (selected == SettingsCategory.DISPLAY) Hint(stringResource(R.string.game_restart_fps_hint))
    SettingsGroup(selected == SettingsCategory.CONTROLS) {
      androidx.compose.runtime.key(gameKey, experienceRevision) { GameGyroscopeRows(overrides) }
      SettingsTarget(R.string.game_light_gun) {
        val enabled = values[GameSetting.TOUCH_LIGHT_GUN] == "true"
        ListItem(
          headlineContent = { Text(stringResource(R.string.game_light_gun)) },
          supportingContent = { Text(stringResource(R.string.game_light_gun_description)) },
          trailingContent = {
            androidx.compose.material3.Switch(enabled, onCheckedChange = { value ->
              overrides[GameSetting.TOUCH_LIGHT_GUN] = value.toString()
              values[GameSetting.TOUCH_LIGHT_GUN] = value.toString()
            })
          },
        )
      }
      // this game's own layout of the on-screen controls, and its swipe to look, custom buttons and the rest
      var ownLayout by remember(gameKey) { mutableStateOf(OverlayStore.hasOwn(context, gameKey)) }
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
              OverlayStore.reset(context, gameKey)
              ownLayout = false
            },
          )
        }
      }
      TouchLookSettings(gameKey)
    }
    SettingsGroup(selected == SettingsCategory.GRAPHICS) {
      SettingsTarget(R.string.settings_gpu_driver_title) {
        GameDriverRow(driverChoice) { choice ->
          overrides.gpuDriver = choice
          driverChoice = choice
        }
      }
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
    for ((section, items) in SECTIONS) {
      SettingsGroup(selected == category(section)) {
        Section(stringResource(section))
        for (item in items) {
          val own = values[item.setting]
          SettingsTarget(item.title) {
            ListItem(
              headlineContent = { Text(stringResource(item.title)) },
              supportingContent = {
                if (own != null) {
                  Text(
                    stringResource(R.string.game_settings_this_game, item.label(own)),
                    color = MaterialTheme.colorScheme.primary,
                  )
                } else {
                  Text(stringResource(R.string.game_settings_global, item.label(item.global(prefs))))
                }
              },
              modifier = Modifier.clickable { editing = item },
            )
          }
          if (item.setting == GameSetting.HORPLUS) Hint(stringResource(R.string.settings_horplus_desc))
        }
      }
    }
    SettingsGroup(selected == SettingsCategory.GRAPHICS) {
      PictureSettingsSection(prefs, game = true, values = values) { setting, value ->
        overrides[setting] = value; values[setting] = value
      }
    }
    if (selected != SettingsCategory.CONTROLS) {
      androidx.compose.runtime.key(experienceRevision) { ExperienceSettingsSection(selected, gameKey) }
    }
  }

  if (resetting) ConfirmDialog(
    title = stringResource(R.string.ui_reset_game_title), text = stringResource(R.string.ui_reset_game_desc),
    confirm = stringResource(R.string.game_settings_reset),
    onConfirm = { overrides.clear(); com.rfandango.haku_x.data.ExperienceStore(context).clear(gameKey)
      experienceRevision++; GameSetting.entries.forEach { values[it] = null }; driverChoice = null; resetting = false },
    onDismiss = { resetting = false },
  )

  editing?.let { item ->
    val useGlobal = stringResource(R.string.game_settings_use_global, item.label(item.global(prefs)))
    ChoiceDialog(
      title = stringResource(item.title),
      options = listOf<String?>(null).map { it to useGlobal } + item.values.map { it to item.label(it) },
      current = values[item.setting],
      onPick = { v ->
        overrides[item.setting] = v
        values[item.setting] = v
        editing = null
      },
      onDismiss = { editing = null },
    )
  }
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

private data class GameDriverChoices(val global: String?, val packages: Map<String, String>)

@Composable
private fun GameDriverRow(current: String?, onPick: (String?) -> Unit) {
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
        Text(when {
          current == null -> stringResource(R.string.game_settings_global, global)
          selected != null -> stringResource(R.string.game_settings_this_game, selected)
          else -> stringResource(R.string.game_settings_gpu_driver_unavailable, current)
        }, color = if (current != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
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
