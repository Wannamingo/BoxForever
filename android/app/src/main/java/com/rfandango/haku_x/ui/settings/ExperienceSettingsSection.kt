package com.rfandango.haku_x.ui.settings

import android.app.AlertDialog as PlatformAlertDialog
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.*
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.Section
import com.rfandango.haku_x.ui.common.SwitchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val subtitleRegions = listOf(R.string.bf_subtitle_bottom,R.string.bf_subtitle_center,R.string.bf_subtitle_top,R.string.tr_auto,R.string.tr_custom)
internal val translationLabels = listOf(R.string.bf_en,R.string.bf_ja,R.string.bf_de,R.string.bf_fr,
  R.string.bf_it,R.string.bf_es,R.string.bf_pt)
internal val latencyLabels = listOf(R.string.bf_standard,R.string.bf_dynamic,R.string.bf_minimum)

internal fun experienceLabel(field: ExperienceSetting): Int = when (field) {
  ExperienceSetting.AUTO_PERFORMANCE -> R.string.exp_auto_performance
  ExperienceSetting.ANISOTROPY -> R.string.renderer_anisotropy
  ExperienceSetting.DYNAMIC -> R.string.renderer_dynamic
  ExperienceSetting.DYNAMIC_MIN -> R.string.renderer_dynamic_min
  ExperienceSetting.DYNAMIC_MAX -> R.string.renderer_dynamic_max
  ExperienceSetting.DYNAMIC_TARGET -> R.string.renderer_dynamic_target
  ExperienceSetting.POST_SHADER -> R.string.shader_title
  ExperienceSetting.POST_MASK, ExperienceSetting.POST_MASK_SIZE, ExperienceSetting.POST_MASK_STRENGTH,
  ExperienceSetting.POST_SCANLINES, ExperienceSetting.POST_GLOW, ExperienceSetting.POST_BLUR,
  ExperienceSetting.POST_CURVATURE, ExperienceSetting.VHS_COLOR_BLEED, ExperienceSetting.VHS_LINE_JITTER,
  ExperienceSetting.VHS_TAPE_NOISE -> PostShaders.title(field)
  ExperienceSetting.MOVIE_ASPECT -> R.string.renderer_movie_aspect
  ExperienceSetting.FAST_FORWARD_SPEED -> R.string.fast_forward_speed
  ExperienceSetting.HUD_REFERENCE_FPS -> R.string.hud_reference_title
  ExperienceSetting.GAIN -> R.string.bf_gain
  ExperienceSetting.EQ_LOW -> R.string.bf_eq_low
  ExperienceSetting.EQ_MID -> R.string.bf_eq_mid
  ExperienceSetting.EQ_HIGH -> R.string.bf_eq_high
  ExperienceSetting.BASS -> R.string.bf_bass
  ExperienceSetting.NIGHT -> R.string.bf_night
  ExperienceSetting.MONO -> R.string.bf_mono
  ExperienceSetting.AUDIO_SYNC -> R.string.bf_audio_sync
  ExperienceSetting.SLOT_ADVANCE -> R.string.bf_slot_advance
  ExperienceSetting.MENU_MODE -> R.string.menu_mode
  ExperienceSetting.MENU_TIMEOUT -> R.string.menu_timeout
  ExperienceSetting.MENU_SIZE -> R.string.menu_size
  ExperienceSetting.MENU_OPACITY -> R.string.menu_opacity
  ExperienceSetting.MENU_GESTURE -> R.string.menu_gesture
  ExperienceSetting.INPUT_LATENCY -> R.string.bf_input_latency
  ExperienceSetting.TEXT_TARGET -> R.string.tr_target
  ExperienceSetting.TEXT_SOURCE -> R.string.tr_origin
  ExperienceSetting.TEXT_ENGINE -> R.string.tr_engine
  ExperienceSetting.GOOGLE_CREDIT -> R.string.tr_google_visibility
  ExperienceSetting.TEXT_ADAPT -> R.string.tr_adapt
  ExperienceSetting.TEXT_VOTE -> R.string.tr_vote
  ExperienceSetting.TEXT_INK -> R.string.tr_ink
  ExperienceSetting.TEXT_CACHE -> R.string.tr_persist
  ExperienceSetting.TEXT_FONT -> R.string.tr_font
  ExperienceSetting.TEXT_ALPHA -> R.string.tr_alpha
  ExperienceSetting.TEXT_COLOR -> R.string.tr_color
  ExperienceSetting.TEXT_POS -> R.string.tr_pos
  ExperienceSetting.TEXT_X, ExperienceSetting.TEXT_Y, ExperienceSetting.TEXT_R, ExperienceSetting.TEXT_B -> R.string.tr_area
  ExperienceSetting.OCR_SOURCE -> R.string.bf_ocr_source
  ExperienceSetting.OCR_PAUSE -> R.string.bf_ocr_pause
  ExperienceSetting.AUTO_SUBTITLES -> R.string.bf_auto_subtitles
  ExperienceSetting.SUBTITLE_INTERVAL -> R.string.bf_subtitle_interval
  ExperienceSetting.SUBTITLE_REGION -> R.string.bf_subtitle_region
  ExperienceSetting.VOLUME -> R.string.exp_volume
  ExperienceSetting.MUTE -> R.string.exp_mute
  ExperienceSetting.AUDIO_BUFFER -> R.string.exp_audio_buffer
  ExperienceSetting.HRTF -> R.string.exp_hrtf
  ExperienceSetting.CROP_LEFT -> R.string.exp_crop_left
  ExperienceSetting.CROP_RIGHT -> R.string.exp_crop_right
  ExperienceSetting.CROP_TOP -> R.string.exp_crop_top
  ExperienceSetting.CROP_BOTTOM -> R.string.exp_crop_bottom
  ExperienceSetting.ZOOM -> R.string.exp_zoom
  ExperienceSetting.SHIFT_X -> R.string.exp_shift_x
  ExperienceSetting.SHIFT_Y -> R.string.exp_shift_y
  ExperienceSetting.REFRESH_RATE -> R.string.exp_refresh
  ExperienceSetting.AUTO_SAVE -> R.string.exp_autosave
  ExperienceSetting.OFFER_RESUME -> R.string.exp_resume
  ExperienceSetting.THERMAL_WARNING -> R.string.exp_thermal
  ExperienceSetting.SOC_WARNING -> R.string.exp_soc_limit
  ExperienceSetting.BATTERY_WARNING -> R.string.exp_battery_limit
}

// Shared by the two settings screens, search and per-game reset. Keep the
// display order independent of the order in the persisted settings enum.
internal val translationRows = listOf(
  ExperienceSetting.AUTO_SUBTITLES, ExperienceSetting.OCR_SOURCE, ExperienceSetting.TEXT_TARGET,
  ExperienceSetting.TEXT_ENGINE, ExperienceSetting.GOOGLE_CREDIT, ExperienceSetting.TEXT_SOURCE,
  ExperienceSetting.OCR_PAUSE, ExperienceSetting.SUBTITLE_REGION, ExperienceSetting.SUBTITLE_INTERVAL,
  ExperienceSetting.TEXT_ADAPT, ExperienceSetting.TEXT_VOTE, ExperienceSetting.TEXT_INK,
  ExperienceSetting.TEXT_FONT, ExperienceSetting.TEXT_COLOR, ExperienceSetting.TEXT_ALPHA,
  ExperienceSetting.TEXT_POS, ExperienceSetting.TEXT_CACHE,
)

internal fun experienceCategory(field: ExperienceSetting) = when (field) {
  ExperienceSetting.AUTO_PERFORMANCE,ExperienceSetting.ANISOTROPY,ExperienceSetting.DYNAMIC,ExperienceSetting.DYNAMIC_MIN,
  ExperienceSetting.DYNAMIC_MAX,ExperienceSetting.DYNAMIC_TARGET -> SettingsCategory.GRAPHICS
  ExperienceSetting.GAIN, ExperienceSetting.EQ_LOW, ExperienceSetting.EQ_MID, ExperienceSetting.EQ_HIGH, ExperienceSetting.BASS, ExperienceSetting.NIGHT, ExperienceSetting.MONO, ExperienceSetting.AUDIO_SYNC -> SettingsCategory.AUDIO
  in translationRows, in cropFields -> SettingsCategory.TRANSLATION
  ExperienceSetting.SLOT_ADVANCE -> SettingsCategory.GAMES
  in MenuPolicy.fields, ExperienceSetting.INPUT_LATENCY -> SettingsCategory.CONTROLS
  ExperienceSetting.VOLUME, ExperienceSetting.MUTE, ExperienceSetting.AUDIO_BUFFER, ExperienceSetting.HRTF -> SettingsCategory.AUDIO
  ExperienceSetting.AUTO_SAVE, ExperienceSetting.OFFER_RESUME -> SettingsCategory.GAMES
  ExperienceSetting.FAST_FORWARD_SPEED -> SettingsCategory.CONTROLS
  else -> SettingsCategory.DISPLAY
}

// The library always offers launch choices. Keep the old preference readable in profiles only.
private val cropFields=listOf(ExperienceSetting.TEXT_X, ExperienceSetting.TEXT_Y, ExperienceSetting.TEXT_R, ExperienceSetting.TEXT_B)
internal val ExperienceIndex = ExperienceSetting.entries.filter { it != ExperienceSetting.OFFER_RESUME && it != ExperienceSetting.GOOGLE_CREDIT && it !in cropFields }.map {
  SettingsEntry(experienceLabel(it), experienceCategory(it), it.key.replace('_', ' ') +
    if (it == ExperienceSetting.TEXT_ENGINE) " google translate opus visibility brightness opacity перевод яркость прозрачность подпись" else if (it in PostShaders.allFields) " shader mask crt vhs tape lcd oled pixels scanline glow blur curvature шейдер маска кассета видеокассета пиксели строки свечение размытие выпуклость" else "")
} + listOf(SettingsEntry(R.string.exp_hotkeys, SettingsCategory.CONTROLS, "hotkey shortcut screenshot quick save сочетания снимок быстрое сохранение"),
  SettingsEntry(R.string.exp_profiles, SettingsCategory.APP, "profile export import copy профиль экспорт импорт копировать"),
  SettingsEntry(R.string.exp_key_loupe, SettingsCategory.CONTROLS, "loupe zoom magnifier лупа увеличение кнопка",
    R.string.ux_loupe_search_path),
  SettingsEntry(R.string.replay_save, SettingsCategory.CONTROLS, "video replay clip shortcut клип видеоповтор сочетание",
    R.string.ux_loupe_search_path),
  SettingsEntry(R.string.rewind_back_key, SettingsCategory.CONTROLS, "rewind back shortcut перемотка назад кнопка"),
  SettingsEntry(R.string.rewind_forward_key, SettingsCategory.CONTROLS, "rewind forward turbo shortcut перемотка вперед вперёд кнопка ускорение"),
  SettingsEntry(R.string.menu_button_title, SettingsCategory.CONTROLS,
    "menu button hide auto pause guide select start меню скрыть кнопка пауза геймпад"),
  SettingsEntry(R.string.tr_panel, SettingsCategory.TRANSLATION, "translation subtitles перевод субтитры"),
  SettingsEntry(R.string.bf_model_title, SettingsCategory.TRANSLATION, "translation languages download OCR субтитры языки скачать перевод"),
  replayCommandEntry)

@Composable
internal fun ColumnScope.ExperienceSettingsSection(category: SettingsCategory, gameKey: String? = null, panel: Panel, autoOnly: Boolean = false) {
  val context = LocalContext.current
  val store = remember { ExperienceStore(context) }
  var revision by remember { mutableIntStateOf(0) }
  if (panel == Panel.MENU_BUTTON) {
    MenuButtonSettings(store, gameKey)
    HotkeysSection(store, gameKey, menuOnly = true)
    return
  }
  val effective = remember(revision) { store.effective(gameKey) }
  val own = remember(revision) { store.own(gameKey) }
  var capabilities by remember { mutableStateOf<RendererCapabilities?>(null) }
  LaunchedEffect(Unit) { capabilities=withContext(Dispatchers.IO) { RendererCapabilitiesStore(context).read() } }
  var choosing by remember { mutableStateOf<ExperienceSetting?>(null) }
  fun update(field: ExperienceSetting, value: Int?) {
    runCatching { store.set(field, value, gameKey) }.onSuccess { revision++ }
      .onFailure { Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
  }
  val profiles = listOf(R.string.bf_standard,R.string.bf_portable,R.string.bf_phones,R.string.bf_movie,R.string.bf_night)
  var profileDialog by remember { mutableStateOf(false) }
  val sources = translationLabels
  val latency = latencyLabels
  if (profileDialog) ChoiceDialog(title=stringResource(R.string.bf_profile),
    options=profiles.mapIndexed { i, label -> i to stringResource(label) },
    current=PlayControls.profiles.indexOfFirst { profile -> profile.all { effective[it.key] == it.value } },
    onPick={ index ->
      runCatching { store.setAll(PlayControls.profiles[index],gameKey) }.onSuccess { revision++ }
        .onFailure { Toast.makeText(context,R.string.extra_save_failed,Toast.LENGTH_LONG).show() }
      profileDialog=false
    }, onDismiss={profileDialog=false})
  if (panel == Panel.POST) PostShaderSettingsSection(gameKey)
  val fields = if (panel == Panel.TRANSLATION) translationRows else ExperienceSetting.entries.filter { it != ExperienceSetting.OFFER_RESUME &&
    it !in cropFields && it != ExperienceSetting.FAST_FORWARD_SPEED &&
    it !in PostShaders.allFields && experienceCategory(it) == category &&
    panelFor(category, experienceLabel(it)) == panel &&
    (if (autoOnly) it == ExperienceSetting.AUTO_PERFORMANCE else it != ExperienceSetting.AUTO_PERFORMANCE) }
  if (fields.isNotEmpty()) SettingsGroup(true) {
    if (panel == Panel.DYNAMIC) Text(stringResource(R.string.center_exp),
      color = if (MaterialTheme.colorScheme.surface.luminance() < .5f) Color(0xffffc45d) else Color(0xff874800),
      style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp,vertical = 8.dp))
    if (panel != Panel.RESOLUTION && panel != Panel.DYNAMIC && category != SettingsCategory.GAMES && panel != Panel.TRANSLATION) Hint(stringResource(when (category) {
      SettingsCategory.AUDIO -> R.string.exp_audio_desc
      SettingsCategory.GRAPHICS -> if(autoOnly) R.string.exp_auto_performance_desc else R.string.settings_applies_next_start
      else -> R.string.exp_runtime_desc
    }))
    if (panel == Panel.FRAMING) TextButton(onClick = {
      for (field in listOf(ExperienceSetting.CROP_LEFT,ExperienceSetting.CROP_RIGHT,ExperienceSetting.CROP_TOP,
        ExperienceSetting.CROP_BOTTOM,ExperienceSetting.ZOOM,ExperienceSetting.SHIFT_X,ExperienceSetting.SHIFT_Y))
        update(field, if (gameKey != null) null else field.default)
    }) { Text(stringResource(R.string.exp_reset_framing)) }
    if (panel == Panel.VOLUME) {
      TextButton(onClick={profileDialog=true}) { Text(stringResource(R.string.bf_profile)) }
      Hint(stringResource(R.string.bf_audio_note))
    }
    if(panel==Panel.TRANSLATION) {
      SettingsTarget(R.string.tr_panel) { Hint(stringResource(R.string.tr_hint)) }
    }
    val db = stringResource(R.string.bf_unit)
    for (field in fields) {
      if (field == ExperienceSetting.GOOGLE_CREDIT && effective.translationProvider != TranslationProvider.GOOGLE) continue
      if (panel == Panel.DYNAMIC && field != ExperienceSetting.DYNAMIC &&
        effective[ExperienceSetting.DYNAMIC] == 0) continue
      when (field) {
        ExperienceSetting.TEXT_ENGINE, ExperienceSetting.TEXT_SOURCE,
        ExperienceSetting.TEXT_FONT, ExperienceSetting.TEXT_CACHE -> Spacer(Modifier.height(8.dp))
        else -> Unit
      }
      val value = effective[field]
      val title = stringResource(experienceLabel(field))
      val inherited = gameKey != null && field !in own
      SettingsTarget(experienceLabel(field)) {
        when (field) {
          ExperienceSetting.TEXT_TARGET, ExperienceSetting.TEXT_SOURCE, ExperienceSetting.TEXT_ENGINE, ExperienceSetting.TEXT_COLOR, ExperienceSetting.TEXT_POS,
          ExperienceSetting.SUBTITLE_INTERVAL, ExperienceSetting.SUBTITLE_REGION, ExperienceSetting.OCR_SOURCE, ExperienceSetting.INPUT_LATENCY,
          ExperienceSetting.DYNAMIC_MIN,ExperienceSetting.DYNAMIC_MAX,ExperienceSetting.DYNAMIC_TARGET,
          ExperienceSetting.POST_SHADER,ExperienceSetting.MOVIE_ASPECT,ExperienceSetting.HUD_REFERENCE_FPS,
          ExperienceSetting.ANISOTROPY,ExperienceSetting.AUDIO_BUFFER, ExperienceSetting.REFRESH_RATE -> ListItem(
            headlineContent = { Text(title) }, supportingContent = { Text(
              (if (inherited) stringResource(R.string.exp_inherited) + " " else "") +
                if(field in captionChoices) stringResource(captionChoices.getValue(field)[value])
                else if(field==ExperienceSetting.SUBTITLE_INTERVAL) scanIntervalLabel(value)+" · "+stringResource(R.string.bf_interval_hint)
                else if(field==ExperienceSetting.SUBTITLE_REGION) stringResource(subtitleRegions[value])
                else if(field==ExperienceSetting.OCR_SOURCE) stringResource(sources[value])+" · "+stringResource(R.string.tr_mixed)
                else if(field==ExperienceSetting.INPUT_LATENCY) stringResource(latency[value])+" · "+stringResource(R.string.bf_latency_note)
                else if(field==ExperienceSetting.DYNAMIC_TARGET) "$value FPS"
                else if(field==ExperienceSetting.DYNAMIC_MIN||field==ExperienceSetting.DYNAMIC_MAX) scaleLabel(RenderScale.dynamicScale(value))
                else if(field==ExperienceSetting.POST_SHADER) stringResource(PostShaders.label(value))+" · "+stringResource(R.string.shader_desc)
                else if(field==ExperienceSetting.MOVIE_ASPECT) stringResource(movieLabel(value))+" · "+stringResource(R.string.renderer_movie_desc)
                else if(field==ExperienceSetting.HUD_REFERENCE_FPS)
                  (if(value==0) stringResource(R.string.hud_reference_none) else "$value FPS")+" · "+stringResource(R.string.hud_reference_desc)
                else if(field==ExperienceSetting.ANISOTROPY) (if(value==0) stringResource(R.string.renderer_original) else "${value}×") +
                  if(capabilities==null) " · "+stringResource(R.string.renderer_caps_unknown) else ""
                else if (field == ExperienceSetting.AUDIO_BUFFER) stringResource(bufferLabel(value))
                else if (value == 0) stringResource(R.string.exp_auto) else "$value Hz"
            ) }, modifier = Modifier.clickable { choosing = field })
          ExperienceSetting.BASS, ExperienceSetting.NIGHT, ExperienceSetting.MONO, ExperienceSetting.AUDIO_SYNC, ExperienceSetting.SLOT_ADVANCE, ExperienceSetting.OCR_PAUSE,
          ExperienceSetting.TEXT_ADAPT, ExperienceSetting.TEXT_VOTE, ExperienceSetting.TEXT_INK, ExperienceSetting.TEXT_CACHE,
          ExperienceSetting.AUTO_SUBTITLES,
          ExperienceSetting.DYNAMIC,ExperienceSetting.AUTO_PERFORMANCE, ExperienceSetting.MUTE, ExperienceSetting.HRTF, ExperienceSetting.AUTO_SAVE,
          ExperienceSetting.OFFER_RESUME, ExperienceSetting.THERMAL_WARNING -> SwitchItem(title,
            when (field) {
              ExperienceSetting.AUTO_PERFORMANCE -> stringResource(R.string.settings_applies_next_start)
              ExperienceSetting.DYNAMIC -> stringResource(R.string.renderer_dynamic_desc)
              ExperienceSetting.SLOT_ADVANCE -> stringResource(R.string.bf_slot_note)
              ExperienceSetting.TEXT_CACHE -> stringResource(R.string.tr_cache_help)
              ExperienceSetting.AUTO_SUBTITLES -> stringResource(if(effective[ExperienceSetting.TEXT_SOURCE]==0) R.string.bf_subtitle_hint else R.string.tr_live_speech)
              ExperienceSetting.OCR_PAUSE -> stringResource(R.string.bf_manual_pause)
              ExperienceSetting.AUDIO_SYNC -> stringResource(R.string.bf_sync_note)
              ExperienceSetting.AUTO_SAVE -> stringResource(R.string.exp_autosave_desc)
              ExperienceSetting.OFFER_RESUME -> stringResource(R.string.exp_resume_desc)
              ExperienceSetting.THERMAL_WARNING -> stringResource(R.string.exp_thermal_desc)
              ExperienceSetting.HRTF -> stringResource(R.string.settings_applies_next_start)
              else -> if (inherited) stringResource(R.string.exp_inherited) else null
            }, value != 0) { update(field, if (it) 1 else 0) }
          ExperienceSetting.GOOGLE_CREDIT -> IntSettingSlider(
            title, value, field.minimum..field.maximum, label = { "$it%" },
            note = if (inherited) stringResource(R.string.exp_inherited) else null,
            preview = { percent -> GoogleCreditPreview(percent, effective[ExperienceSetting.TEXT_ALPHA]) },
            onChange = { update(field, it) })
          else -> IntSettingSlider(title, value, field.minimum..field.maximum,
            step = if (field == ExperienceSetting.VOLUME || field == ExperienceSetting.ZOOM) 5 else 1,
            label = { if (field in PlayControls.equalizer) (if(it>0) "+" else "")+"$it $db" else if (field in listOf(ExperienceSetting.SOC_WARNING, ExperienceSetting.BATTERY_WARNING)) "$it°C" else "$it%" },
            note = if (inherited) stringResource(R.string.exp_inherited) else null,
            onChange = { update(field, it) })
        }
      }
      if (field == ExperienceSetting.TEXT_ENGINE && effective.translationProvider != TranslationProvider.SAVED) {
        TranslationModelRow(effective[ExperienceSetting.OCR_SOURCE],effective[ExperienceSetting.TEXT_TARGET],effective.translationProvider)
      }
      if (field == ExperienceSetting.TEXT_SOURCE) SpeechModelRow()
      if (field == ExperienceSetting.SUBTITLE_REGION && value==4) AreaPicker(effective) { crop ->
        val coords=crop?.let { listOf(it.x,it.y,it.right,it.bottom) }
        runCatching { store.setAll(cropFields.mapIndexed { i,k -> k to coords?.get(i) }.toMap(),gameKey) }
          .onSuccess { revision++ }.onFailure { Toast.makeText(context,R.string.extra_save_failed,Toast.LENGTH_SHORT).show() }
      }
      if (gameKey != null && field in own) TextButton(onClick = { update(field, null) }) {
        Text(stringResource(R.string.extra_picture_use_global_value))
      }
    }
    if (panel == Panel.TRANSLATION && gameKey != null) {
      SettingsTarget(R.string.tr_dict) {
        DictionaryRow(gameKey, effective[ExperienceSetting.OCR_SOURCE], effective[ExperienceSetting.TEXT_TARGET],
          effective.translationProvider, effective[ExperienceSetting.GOOGLE_CREDIT])
      }
    }
    if(autoOnly) CalibrationSection(gameKey)
  }
  if (panel == Panel.SPEED) {
    val speed = ExperienceSetting.FAST_FORWARD_SPEED
    SettingsGroup(true) {
      val current = stringResource(fastForwardRateLabel(effective[speed]))
      val change = { choosing = speed }
      val focus = remember { FocusRequester() }
      SettingsTarget(R.string.fast_forward_speed, focus) {
        ListItem(headlineContent = { Text(stringResource(R.string.fast_forward_speed)) },
          supportingContent = { Text(current) }, modifier = Modifier.settingsActionFocus(focus, change).clickable(onClick = change))
      }
      Hint(stringResource(R.string.fast_forward_hint))
      if (gameKey == null) FastForwardEffectsSettings(store)
    }
  }
  if (panel == Panel.KEYS) HotkeysSection(store, gameKey)
  if (panel == Panel.PROFILES) {
    SettingsGroup(true) { SettingsProfilesSection(gameKey) { revision++ } }
  }
  choosing?.let { field ->
    val values = if(field in captionChoices) captionChoices.getValue(field).indices.toList()
    else if (field==ExperienceSetting.SUBTITLE_INTERVAL) PlayControls.subtitleIntervals.indices.toList()
    else if (field==ExperienceSetting.SUBTITLE_REGION) subtitleRegions.indices.toList()
    else if(field==ExperienceSetting.OCR_SOURCE) sources.indices.toList() else if(field==ExperienceSetting.INPUT_LATENCY) latency.indices.toList() else if(field==ExperienceSetting.DYNAMIC_TARGET) (30..120 step 5).toList()
    else if(field==ExperienceSetting.DYNAMIC_MIN) RenderScale.dynamicChoices
    else if(field==ExperienceSetting.DYNAMIC_MAX) RenderScale.dynamicChoices.filter {
      RenderScale.dynamicSteps(it) >= RenderScale.dynamicSteps(effective[ExperienceSetting.DYNAMIC_MIN])
    }
    else if(field==ExperienceSetting.POST_SHADER) PostShaders.modes
    else if(field==ExperienceSetting.MOVIE_ASPECT) listOf(0,1,2,3)
    else if(field==ExperienceSetting.HUD_REFERENCE_FPS) EmulationSpeed.referenceRates
    else if(field==ExperienceSetting.FAST_FORWARD_SPEED) listOf(150, 200)
    else if(field==ExperienceSetting.ANISOTROPY) capabilities?.anisotropyChoices?:listOf(0)
    else if (field == ExperienceSetting.AUDIO_BUFFER) listOf(0, 1, 2) else {
      @Suppress("DEPRECATION") val display = context.getSystemService(android.view.WindowManager::class.java).defaultDisplay
      listOf(0) + display.supportedModes.filter {
        it.physicalWidth == display.mode.physicalWidth && it.physicalHeight == display.mode.physicalHeight
      }.map { it.refreshRate.toInt() }.distinct().sorted()
    }
    ChoiceDialog(title = stringResource(experienceLabel(field)), options =
      (if (gameKey != null) listOf<Int?>(null) else emptyList()) .map { it to stringResource(R.string.extra_picture_use_global_value) } +
        values.map { it as Int? to if(field in captionChoices) stringResource(captionChoices.getValue(field)[it])
          else if (field==ExperienceSetting.SUBTITLE_INTERVAL) scanIntervalLabel(it)
          else if (field==ExperienceSetting.SUBTITLE_REGION) stringResource(subtitleRegions[it])
          else if(field==ExperienceSetting.OCR_SOURCE) stringResource(sources[it]) else if(field==ExperienceSetting.INPUT_LATENCY) stringResource(latency[it]) else if(field==ExperienceSetting.DYNAMIC_TARGET) "$it FPS"
          else if(field==ExperienceSetting.DYNAMIC_MIN||field==ExperienceSetting.DYNAMIC_MAX) scaleLabel(RenderScale.dynamicScale(it))
          else if(field==ExperienceSetting.POST_SHADER) stringResource(PostShaders.label(it))
          else if(field==ExperienceSetting.MOVIE_ASPECT) stringResource(movieLabel(it))
          else if(field==ExperienceSetting.FAST_FORWARD_SPEED) stringResource(fastForwardRateLabel(it))
          else if(field==ExperienceSetting.HUD_REFERENCE_FPS) (if(it==0) stringResource(R.string.hud_reference_none) else "$it FPS")
          else if(field==ExperienceSetting.ANISOTROPY) (if(it==0) stringResource(R.string.renderer_original) else "${it}×")
          else if (field == ExperienceSetting.AUDIO_BUFFER) stringResource(bufferLabel(it))
          else if (it == 0) stringResource(R.string.exp_auto) else "$it Hz" },
      current = if (gameKey != null && field !in own) null else effective[field],
      onPick = { update(field, it); choosing = null }, onDismiss = { choosing = null })
  }
}

@Composable private fun CalibrationSection(gameKey:String?) {
  val context=LocalContext.current
  var measured by remember(gameKey) { mutableStateOf<CalibrationRun?>(null) }
  var pending by remember { mutableStateOf<CalibrationSession?>(null) }
  LaunchedEffect(gameKey) {
    withContext(Dispatchers.IO) {
      val store=CalibrationStore(context)
      measured=gameKey?.let(store::measured);pending=store.pending()?.takeIf { it.phase !in listOf("complete","discarded") }
    }
  }
  val result=measured
  Hint(if(result==null) stringResource(R.string.cal_not_measured)
    else stringResource(R.string.cal_saved,com.rfandango.haku_x.GameCalibration.describe(context,result.options),result.metrics!!.fps,result.metrics.p95Ms))
  TextButton(onClick={
    val active=CalibrationStore.activeGame(context)
    if(gameKey!=null && active==gameKey) context.startActivity(android.content.Intent(context,com.rfandango.haku_x.NativeCoreActivity::class.java)
      .putExtra(com.rfandango.haku_x.GameCalibration.EXTRA_REQUEST,gameKey)
      .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
    else Toast.makeText(context,R.string.cal_open_game,Toast.LENGTH_LONG).show()
  }) { Text(stringResource(if(result==null) R.string.cal_title else R.string.cal_repeat)) }
  if(pending!=null) TextButton(onClick={
    val active=CalibrationStore.activeGame(context)
    if(active!=null) context.startActivity(android.content.Intent(context,com.rfandango.haku_x.NativeCoreActivity::class.java)
      .putExtra(com.rfandango.haku_x.GameCalibration.EXTRA_REQUEST,active)
      .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
    else context.startActivity(android.content.Intent(context,com.rfandango.haku_x.CalibrationActivity::class.java)
      .putExtra(com.rfandango.haku_x.GameCalibration.EXTRA_SESSION,pending!!.id))
  }) { Text(stringResource(R.string.cal_recover)) }
}

private fun bufferLabel(value: Int) = when (value) {
  0 -> R.string.exp_audio_low; 2 -> R.string.exp_audio_stable; else -> R.string.exp_audio_balanced
}
private fun movieLabel(value:Int)=when(value) {
  1->R.string.renderer_movie_43;2->R.string.renderer_movie_169;3->R.string.renderer_movie_auto;else->R.string.renderer_movie_original
}
private fun fastForwardRateLabel(value: Int) = if (value == 200) R.string.fast_forward_200 else R.string.fast_forward_150

internal fun hotkeyLabel(action: HotkeyAction) = when (action) {
  HotkeyAction.SLOT_PREV -> R.string.bf_slot_prev
  HotkeyAction.SLOT_NEXT -> R.string.bf_slot_next
  HotkeyAction.FILTER_PREV -> R.string.bf_filter_prev
  HotkeyAction.FILTER_NEXT -> R.string.bf_filter_next
  HotkeyAction.FILTER_OFF -> R.string.bf_filter_off
  HotkeyAction.FILTER_COMPARE -> R.string.bf_filter_compare
  HotkeyAction.TRANSLATE -> R.string.bf_translate
  HotkeyAction.AUTO_SUBTITLES -> R.string.bf_auto_subtitles
  HotkeyAction.MENU -> R.string.exp_key_menu
  HotkeyAction.SCREENSHOT -> R.string.exp_key_screenshot
  HotkeyAction.SAVE_VIDEO_REPLAY -> R.string.replay_save
  HotkeyAction.LOUPE -> R.string.exp_key_loupe
  HotkeyAction.REWIND_BACK -> R.string.rewind_back_key
  HotkeyAction.REWIND_FORWARD -> R.string.rewind_forward_key
  HotkeyAction.QUICK_SAVE -> R.string.exp_key_save
  HotkeyAction.QUICK_LOAD -> R.string.exp_key_load
  HotkeyAction.SAVE_MENU -> R.string.overlay_menu_save_state
  HotkeyAction.LOAD_MENU -> R.string.overlay_menu_load_state
  HotkeyAction.MOVIE_ASPECT -> R.string.renderer_movie_toggle
  HotkeyAction.EXIT_LIBRARY -> R.string.overlay_menu_exit
  HotkeyAction.HUD_CYCLE -> R.string.hud_cycle
  HotkeyAction.EXIT_APP -> R.string.exp_key_exit_app
}

@Composable internal fun shortcutLabel(code: Int): String {
  if (code == MenuPolicy.SELECT_START) return "Select + Start"
  if (ShoulderShortcuts.valid(code)) return ShoulderShortcuts.label(code) + if (ShoulderShortcuts.long(code)) " · 700 ms" else ""
  val key = kotlin.math.abs(code)
  val scanCode = ShortcutButton.scanCode(key)
  val button = when {
    scanCode != null -> stringResource(R.string.fast_forward_scan_code, scanCode)
    key in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16 ->
      stringResource(R.string.fast_forward_button_number, key - KeyEvent.KEYCODE_BUTTON_1 + 1)
    key == KeyEvent.KEYCODE_BUTTON_THUMBL -> "L3"
    key == KeyEvent.KEYCODE_BUTTON_THUMBR -> "R3"
    else -> KeyEvent.keyCodeToString(key).removePrefix("KEYCODE_BUTTON_").removePrefix("KEYCODE_")
  }
  return if (code < 0) button else "Select + $button"
}

private const val CAPTURE_SHORTCUT_BUTTON = Int.MIN_VALUE

@Composable private fun HotkeysSection(store: ExperienceStore, game: String?, menuOnly: Boolean = false) {
  val context = LocalContext.current
  var bindings by remember { mutableStateOf(store.hotkeys(game)) }
  var editing by remember { mutableStateOf<HotkeyAction?>(null) }
  var capturing by remember { mutableStateOf<HotkeyAction?>(null) }
  var applyingPreset by remember { mutableStateOf(false) }
  fun bind(action: HotkeyAction, code: Int) {
    val clash=bindings.entries.filter { it.key!=action && ShoulderShortcuts.conflict(action,code,it.key,it.value) }
    if(clash.isNotEmpty()) {
      PlatformAlertDialog.Builder(context).setTitle(R.string.replace_binding)
        .setMessage(clash.joinToString("\n") { context.getString(hotkeyLabel(it.key)) }).setNegativeButton(android.R.string.cancel,null)
        .setPositiveButton(android.R.string.ok) { _,_ -> runCatching { store.bind(action,code,game) }
          .onSuccess { bindings=store.hotkeys(game); editing=null }
          .onFailure { Toast.makeText(context,R.string.extra_save_failed,Toast.LENGTH_LONG).show() } }.show()
      return
    }
    runCatching { store.bind(action, code, game) }
      .onSuccess { bindings = store.hotkeys(game); editing = null }
      .onFailure { Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
  }
  SettingsGroup(true) {
    if (!menuOnly) {
      SettingsTarget(R.string.exp_hotkeys) {
        Column { Section(stringResource(R.string.exp_hotkeys)); Hint(stringResource(R.string.exp_hotkeys_desc)) }
      }
      if(game!=null) TextButton(onClick={store.resetKeys(game); bindings=store.hotkeys(game)}) { Text(stringResource(R.string.restore_keys)) }
      TextButton(onClick = { applyingPreset = true }) { Text(stringResource(R.string.shoulder_shortcuts_preset)) }
      TextButton(onClick = {
        PlatformAlertDialog.Builder(context).setTitle(R.string.bf_slot_preset).setMessage(R.string.bf_slot_confirm)
          .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok) { _,_ ->
            runCatching { store.applySlotShortcuts(game) }.onSuccess { bindings=store.hotkeys(game) }
              .onFailure { Toast.makeText(context,R.string.extra_save_failed,Toast.LENGTH_LONG).show() }
          }.show()
      }) { Text(stringResource(R.string.bf_slot_preset)) }
    } else Hint(stringResource(R.string.menu_shortcut_hint))
    for (action in HotkeyAction.entries) {
      if (menuOnly && action != HotkeyAction.MENU) continue
      val focus = remember(action) { FocusRequester() }
      val edit = { editing = action }
      SettingsTarget(hotkeyLabel(action), focus) {
        ListItem(headlineContent = { Text(stringResource(hotkeyLabel(action))) },
          supportingContent = { Text(if (bindings[action] == null || bindings[action] == 0) stringResource(R.string.exp_unassigned)
            else if ((action==HotkeyAction.EXIT_APP || action==HotkeyAction.EXIT_LIBRARY) && ShoulderShortcuts.valid(bindings.getValue(action)))
              ShoulderShortcuts.label(bindings.getValue(action))+" · 3 s"
            else if(ShoulderShortcuts.valid(bindings.getValue(action)) && !ShoulderShortcuts.long(bindings.getValue(action)) &&
              bindings.values.contains(ShoulderShortcuts.encode(ShoulderShortcuts.mask(bindings.getValue(action)),true)))
              shortcutLabel(bindings.getValue(action))+" · "+stringResource(R.string.short327)
            else shortcutLabel(bindings.getValue(action))) },
          modifier = Modifier.settingsActionFocus(focus, edit).clickable(onClick = edit))
      }
    }
    if (!menuOnly) ReplaySearchRow()
  }
  if (applyingPreset) AlertDialog(
    onDismissRequest = { applyingPreset = false },
    title = { Text(stringResource(R.string.shoulder_shortcuts_preset)) },
    text = { Text(stringResource(R.string.shoulder_shortcuts_confirm)) },
    confirmButton = {
      TextButton(onClick = {
        runCatching { store.applyShoulderShortcuts(game) }
          .onSuccess { bindings = store.hotkeys(game); applyingPreset = false }
          .onFailure { Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
      }) { Text(stringResource(R.string.overlay_editor_done)) }
    },
    dismissButton = {
      TextButton(onClick = { applyingPreset = false }) { Text(stringResource(android.R.string.cancel)) }
    },
  )
  editing?.let { action ->
    val current = bindings[action] ?: 0
    val options = buildList {
      if (action == HotkeyAction.MENU) add(MenuPolicy.SELECT_START to "Select + Start")
      add(0 to stringResource(R.string.exp_unassigned))
      add(CAPTURE_SHORTCUT_BUTTON+1 to stringResource(R.string.capture_pair))
      add(CAPTURE_SHORTCUT_BUTTON to stringResource(R.string.fast_forward_capture))
      if (current < 0 && (!action.rewind || -current !in ExperienceStore.REWIND_DIRECT_KEYS)) {
        add(current to shortcutLabel(current))
      }
      addAll((ShoulderShortcuts.pairs + ShoulderShortcuts.slots.values).map { it to shortcutLabel(it) })
      addAll(ExperienceStore.HOTKEY_KEYS.filterNot {
        action == HotkeyAction.MENU && it == MenuPolicy.SELECT_START
      }.map { it to shortcutLabel(it) })
      if (action.rewind) addAll(ExperienceStore.REWIND_DIRECT_KEYS.map { -it to shortcutLabel(-it) })
    }
    ChoiceDialog(title = stringResource(hotkeyLabel(action)), options = options, current = current,
      onPick = { code ->
        if (code == CAPTURE_SHORTCUT_BUTTON+1) {
          editing=null
          PadInspector(context,true,game) { bind(action,it) }.show()
        } else if (code == CAPTURE_SHORTCUT_BUTTON) {
          editing = null
          capturing = action
        } else bind(action, code)
      },
      onDismiss = { editing = null })
  }
  capturing?.let { action ->
    DisposableEffect(context, action) {
      var pressedButton: Pair<Int, Int>? = null
      val dialog = PlatformAlertDialog.Builder(context)
        .setTitle(R.string.fast_forward_capture)
        .setMessage(R.string.fast_forward_capture_hint)
        .setNegativeButton(android.R.string.cancel, null)
        .create()
      dialog.setOnKeyListener { _, _, event ->
        val code = ShortcutButton.eventCode(event, Controllers.isGameController(event.device))
          ?: return@setOnKeyListener false
        val button = event.deviceId to code
        when (event.action) {
          KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) pressedButton = button
          KeyEvent.ACTION_UP -> if (pressedButton == button) {
            pressedButton = null
            if (!event.isCanceled) {
              bind(action, -code)
              dialog.dismiss()
            }
          }
        }
        true
      }
      dialog.setOnDismissListener { capturing = null }
      dialog.show()
      onDispose {
        dialog.setOnDismissListener(null)
        dialog.dismiss()
      }
    }
  }
}

@Composable private fun SettingsProfilesSection(gameKey: String?, changed: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  fun report(success: Boolean) = Toast.makeText(context, if (success) R.string.exp_profile_done else R.string.exp_profile_failed, Toast.LENGTH_LONG).show()
  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
    if (uri != null) scope.launch { report(withContext(Dispatchers.IO) { runCatching {
      context.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(SettingsProfileStore(context).export(gameKey)) }
    }.isSuccess }) }
  }
  val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      val success = withContext(Dispatchers.IO) { runCatching {
        val text = context.contentResolver.openInputStream(uri)!!.use { stream ->
          val bytes = ByteArray(65537)
          var size = 0
          while (size < bytes.size) { val count = stream.read(bytes, size, bytes.size - size); if (count < 0) break; size += count }
          require(size <= 65536); bytes.copyOf(size).toString(Charsets.UTF_8)
        }
        SettingsProfileStore(context).importProfile(text, gameKey)
      }.isSuccess }
      report(success)
      if (success) {
        changed()
        (context as? android.app.Activity)?.recreate()
      }
    }
  }
  SettingsTarget(R.string.exp_profiles) {
    ListItem(headlineContent = { Text(stringResource(R.string.exp_profiles)) }, supportingContent = { Text(stringResource(R.string.exp_profiles_desc)) })
  }
  TextButton(onClick = { export.launch("HakuX-Mali-${gameKey ?: "global"}.json") }) { Text(stringResource(R.string.exp_export)) }
  TextButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text(stringResource(R.string.exp_import)) }
}
