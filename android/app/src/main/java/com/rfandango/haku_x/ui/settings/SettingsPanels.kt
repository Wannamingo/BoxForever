package com.rfandango.haku_x.ui.settings

import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.PostShaders
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.ExperienceOptions
import com.rfandango.haku_x.data.TranslationProvider
import com.rfandango.haku_x.data.translationProvider

/** Landing tiles and search results share these destinations in both scopes. */
internal enum class Panel(val label: Int, val artwork: Mark) {
  HOME(R.string.settings_title, Mark.GRID),
  RESOLUTION(R.string.center_resolution, Mark.FRAME),
  FPS(R.string.center_frames, Mark.GAUGE),
  SHADERS(R.string.center_shaders, Mark.LAYERS),
  DRIVER(R.string.settings_gpu_driver_title, Mark.CHIP),
  DYNAMIC(R.string.renderer_dynamic, Mark.SLIDERS),
  AUTO(R.string.exp_auto_performance, Mark.GAUGE),
  RATIO(R.string.center_ratio, Mark.FRAME),
  COLOR(R.string.center_image, Mark.SUN),
  FRAMING(R.string.exp_framing, Mark.SLIDERS),
  HUD(R.string.center_hud, Mark.GAUGE),
  POST(R.string.shader_title, Mark.LAYERS),
  PAD(R.string.center_pad, Mark.PAD),
  KEYBOARD(R.string.center_keyboard, Mark.KEYS),
  TOUCH(R.string.center_touch, Mark.GRID),
  MENU_BUTTON(R.string.menu_button_title, Mark.MENU),
  GYRO(R.string.center_gyro, Mark.GAUGE),
  KEYS(R.string.center_hot, Mark.KEYS),
  SPEED(R.string.fast_forward_speed, Mark.GAUGE),
  VOLUME(R.string.center_sound, Mark.AUDIO),
  SOUND(R.string.center_processing, Mark.SLIDERS),
  MENU_AUDIO(R.string.menu_audio_title, Mark.AUDIO),
  TRANSLATION(R.string.tr_panel, Mark.TRANSLATION),
  LAUNCH(R.string.center_launch, Mark.PLAY),
  FOLDERS(R.string.center_folders, Mark.FOLDER),
  MEDIA(R.string.center_media, Mark.FRAME),
  CLOUD(R.string.center_cloud, Mark.CLOUD),
  DISK(R.string.center_storage, Mark.DISK),
  BACKUP(R.string.center_backup, Mark.FOLDER),
  CONSOLE(R.string.settings_section_console, Mark.CHIP),
  VIDEO(R.string.settings_section_console_video, Mark.DISPLAY),
  NETWORK(R.string.settings_section_network, Mark.CLOUD),
  COMPAT(R.string.game_compatibility_section, Mark.SLIDERS),
  APPEARANCE(R.string.center_ui, Mark.SUN),
  PROFILES(R.string.exp_profiles, Mark.LAYERS),
  UPDATES(R.string.settings_section_updates, Mark.CLOUD),
  LOGS(R.string.center_logs, Mark.GAUGE),
  ABOUT(R.string.settings_about_title, Mark.INFO),
}

internal enum class Mark { CHIP, DISPLAY, PAD, AUDIO, TRANSLATION, GRID, MENU, DISK, SLIDERS, FRAME, GAUGE, LAYERS, SUN, KEYS, PLAY, FOLDER, CLOUD, INFO }

internal val gameSettingsCategories = listOf(
  SettingsCategory.GRAPHICS, SettingsCategory.DISPLAY, SettingsCategory.CONTROLS,
  SettingsCategory.AUDIO, SettingsCategory.TRANSLATION, SettingsCategory.GAMES, SettingsCategory.SYSTEM,
)

internal val SettingsCategory.startPanel: Panel
  get() = if (this == SettingsCategory.TRANSLATION) Panel.TRANSLATION else Panel.HOME

internal fun SettingsEntry.panel() = panelFor(category, title)

internal fun panelFor(category: SettingsCategory, title: Int): Panel = when (category) {
  SettingsCategory.GRAPHICS -> when (title) {
    R.string.extra_profile -> Panel.HOME
    R.string.exp_auto_performance -> Panel.AUTO
    R.string.exp_profiles -> Panel.PROFILES
    R.string.settings_gpu_driver_title -> Panel.DRIVER
    R.string.settings_fps_limit, R.string.settings_uncap -> Panel.FPS
    R.string.settings_async_shaders, R.string.settings_prebuild_shaders -> Panel.SHADERS
    R.string.renderer_dynamic, R.string.renderer_dynamic_min, R.string.renderer_dynamic_max,
    R.string.renderer_dynamic_target -> Panel.DYNAMIC
    else -> Panel.RESOLUTION
  }
  SettingsCategory.DISPLAY -> when (title) {
    R.string.settings_aspect, R.string.settings_horplus, R.string.renderer_movie_aspect,
    R.string.exp_refresh -> Panel.RATIO
    R.string.extra_brightness, R.string.extra_contrast, R.string.extra_gamma,
    R.string.extra_saturation, R.string.extra_sharpness -> Panel.COLOR
    R.string.settings_show_fps, R.string.extra_hud, R.string.settings_show_hitches,
    R.string.exp_thermal, R.string.exp_soc_limit, R.string.exp_battery_limit,
    R.string.hud_reference_title -> Panel.HUD
    else -> if (PostShaders.allFields.any { PostShaders.title(it) == title }) Panel.POST else Panel.FRAMING
  }
  SettingsCategory.CONTROLS -> when (title) {
    R.string.controllers_title, R.string.game_pad_profiles -> Panel.PAD
    R.string.keyboard_controls_title -> Panel.KEYBOARD
    R.string.menu_button_title, R.string.menu_mode, R.string.menu_size, R.string.menu_opacity,
    R.string.menu_gesture, R.string.menu_timeout -> Panel.MENU_BUTTON
    R.string.settings_overlay, R.string.game_touch_profile, R.string.game_light_gun -> Panel.TOUCH
    R.string.game_gyro_mode, R.string.game_gyro_sensitivity -> Panel.GYRO
    R.string.fast_forward_speed, R.string.fast_forward_sound, R.string.fast_forward_vhs -> Panel.SPEED
    else -> Panel.KEYS
  }
  SettingsCategory.AUDIO -> when (title) {
    R.string.bf_gain, R.string.bf_eq_low, R.string.bf_eq_mid, R.string.bf_eq_high, R.string.bf_bass, R.string.bf_night, R.string.bf_mono, R.string.bf_audio_sync,
    R.string.exp_volume, R.string.exp_mute -> Panel.VOLUME
    R.string.menu_audio_music, R.string.menu_audio_track, R.string.menu_audio_import,
    R.string.menu_audio_sounds -> Panel.MENU_AUDIO
    else -> Panel.SOUND
  }
  SettingsCategory.TRANSLATION -> Panel.TRANSLATION
  SettingsCategory.GAMES -> when (title) {
    R.string.settings_games_folder_add, R.string.settings_games_folder_remove, R.string.library_cover_export -> Panel.FOLDERS
    R.string.replay_duration -> Panel.MEDIA
    else -> Panel.LAUNCH
  }
  SettingsCategory.SAVES -> when (title) {
    R.string.state_cloud_title -> Panel.CLOUD
    R.string.hdd_title, R.string.settings_migrate -> Panel.DISK
    else -> Panel.BACKUP
  }
  SettingsCategory.SYSTEM -> when (title) {
    R.string.settings_language, R.string.settings_clock -> Panel.CONSOLE
    R.string.settings_network_mode, R.string.insignia_title -> Panel.NETWORK
    R.string.game_xbox_memory, R.string.game_read_timing -> Panel.COMPAT
    else -> Panel.VIDEO
  }
  SettingsCategory.APP -> when (title) {
    R.string.exp_profiles -> Panel.PROFILES
    R.string.settings_update_check -> Panel.UPDATES
    R.string.settings_export_logs -> Panel.LOGS
    R.string.settings_about_title, R.string.settings_support_title -> Panel.ABOUT
    else -> Panel.APPEARANCE
  }
}

internal fun SettingsEntry.searchDestination(options: ExperienceOptions?): SettingsEntry {
  if (options == null) return this
  val target = when {
    title == R.string.bf_model_title && options.translationProvider == TranslationProvider.SAVED -> R.string.tr_engine
    panel() == Panel.DYNAMIC && options[ExperienceSetting.DYNAMIC] == 0 -> R.string.renderer_dynamic
    panel() == Panel.POST && PostShaders.visibleFields(options[ExperienceSetting.POST_SHADER])
      .none { PostShaders.title(it) == title } -> R.string.shader_title
    title == R.string.extra_profile && options[ExperienceSetting.AUTO_PERFORMANCE] != 0 -> R.string.exp_auto_performance
    else -> return this
  }
  return copy(title = target)
}
