package com.rfandango.haku_x.ui.settings

import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.PostShaders
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.ExperienceOptions
import org.junit.Assert.*
import org.junit.Test

class SettingsPanelsTest {
  @Test fun menuButtonHasItsOwnPanelInControlsForBothScopes() {
    for (field in com.rfandango.haku_x.data.MenuPolicy.fields) {
      assertEquals(SettingsCategory.CONTROLS, experienceCategory(field))
      for (entries in listOf(GlobalSettingsIndex, ExperienceIndex)) {
        assertEquals(Panel.MENU_BUTTON, entries.single { it.title == experienceLabel(field) }.panel())
        assertEquals(Panel.MENU_BUTTON, entries.single { it.title == R.string.menu_button_title }.panel())
      }
    }
    assertEquals(Panel.TOUCH, panelFor(SettingsCategory.CONTROLS, R.string.settings_overlay))
  }

  @Test fun allGlobalCategoriesHaveReachableTiles() {
    val index = GlobalSettingsIndex.groupBy { it.category }
    for (category in SettingsCategory.entries) {
      val panels = index.getValue(category).map { it.panel() }
      assertTrue(category.name, panels.any { it != Panel.HOME })
    }
    assertEquals(listOf(R.string.extra_profile),
      GlobalSettingsIndex.filter { it.panel() == Panel.HOME }.map { it.title })
  }

  @Test fun translationOpensDirectlyInBothScopes() {
    val translation = SettingsCategory.TRANSLATION
    for (tabs in listOf(SettingsCategory.entries, gameSettingsCategories)) {
      val audio = tabs.indexOf(SettingsCategory.AUDIO)
      assertEquals(translation, tabs[audio + 1])
      assertEquals(SettingsCategory.GAMES, tabs[audio + 2])
      assertEquals(1, tabs.count { it == translation })
    }
    assertEquals(Panel.TRANSLATION, translation.startPanel)
    assertEquals(Panel.HOME, SettingsCategory.GAMES.startPanel)
    assertEquals(Mark.TRANSLATION, translation.startPanel.artwork)
    for (index in listOf(GlobalSettingsIndex, ExperienceIndex)) {
      val expected = listOf(R.string.tr_panel, R.string.bf_model_title) +
        translationRows.filterNot { it == ExperienceSetting.GOOGLE_CREDIT }.map { experienceLabel(it) }
      for (title in expected) {
        val entry = index.single { it.title == title }
        assertEquals(translation, entry.category)
        assertEquals(translation.startPanel, entry.panel())
      }
    }
  }

  @Test fun perGameTranslationResetIsIndependentOfLibrary() {
    val fields = ExperienceSetting.entries.filter { experienceCategory(it) == SettingsCategory.TRANSLATION }
    assertEquals(translationRows.size, translationRows.distinct().size)
    assertEquals(ExperienceSetting.AUTO_SUBTITLES, translationRows.first())
    assertEquals(translationRows.toSet() + setOf(ExperienceSetting.TEXT_X, ExperienceSetting.TEXT_Y,
      ExperienceSetting.TEXT_R, ExperienceSetting.TEXT_B), fields.toSet())
    assertTrue(ExperienceSetting.GOOGLE_CREDIT in fields)
    assertEquals(SettingsCategory.GAMES, experienceCategory(ExperienceSetting.SLOT_ADVANCE))
    assertEquals(SettingsCategory.GAMES, experienceCategory(ExperienceSetting.AUTO_SAVE))
  }

  @Test fun modelSearchOpensEngineWhenUsingSavedPhrasesOnly() {
    val entry = ExperienceIndex.single { it.title == R.string.bf_model_title }
    val saved = ExperienceOptions(mapOf(ExperienceSetting.TEXT_ENGINE to 1))
    assertEquals(R.string.tr_engine, entry.searchDestination(saved).title)
    assertEquals(Panel.TRANSLATION, entry.searchDestination(saved).panel())
    assertSame(entry, entry.searchDestination(ExperienceOptions()))
    assertEquals(1, saved[ExperienceSetting.TEXT_ENGINE])
  }

  @Test fun videoOutputRenderingAndDisplayAreSeparate() {
    val index = GlobalSettingsIndex.associate { it.title to it.panel() }
    assertEquals(Panel.VIDEO, index[R.string.settings_720p])
    assertEquals(Panel.RATIO, index[R.string.settings_aspect])
    assertEquals(Panel.RESOLUTION, index[R.string.settings_scale])
    assertEquals(Panel.FPS, index[R.string.settings_fps_limit])
    assertEquals(Panel.HUD, index[R.string.settings_show_fps])
    assertEquals(Panel.DYNAMIC, index[R.string.renderer_dynamic_target])
    assertEquals(Panel.SHADERS, index[R.string.settings_async_shaders])
    for (field in PostShaders.allFields) assertEquals(Panel.POST, index[PostShaders.title(field)])
  }

  @Test fun gameSpecificTargetsKeepTheirOwnDestination() {
    assertEquals(Panel.COMPAT, panelFor(SettingsCategory.SYSTEM, R.string.game_read_timing))
    assertEquals(Panel.COMPAT, panelFor(SettingsCategory.SYSTEM, R.string.game_xbox_memory))
    assertEquals(Panel.GYRO, panelFor(SettingsCategory.CONTROLS, R.string.game_gyro_sensitivity))
    assertEquals(Panel.PAD, panelFor(SettingsCategory.CONTROLS, R.string.game_pad_profiles))
    assertEquals(Panel.TOUCH, panelFor(SettingsCategory.CONTROLS, R.string.game_touch_profile))
    assertEquals(Panel.PROFILES, panelFor(SettingsCategory.GRAPHICS, R.string.exp_profiles))
  }

  @Test fun shortcutsAndTransfersStayInTheirRespectiveScopes() {
    val index = GlobalSettingsIndex.associate { it.title to it.panel() }
    assertEquals(Panel.KEYS, index[R.string.replay_save])
    assertEquals(Panel.KEYBOARD, index[R.string.keyboard_controls_title])
    assertEquals(Panel.KEYBOARD, keyboardSettingsEntry.panel())
    assertEquals(Panel.TRANSLATION, index[R.string.bf_auto_subtitles])
    assertEquals(Panel.TRANSLATION, index[R.string.tr_panel])
    assertEquals(Panel.MEDIA, index[R.string.replay_duration])
    assertEquals(Panel.FOLDERS, index[R.string.library_cover_export])
    assertEquals(Panel.BACKUP, index[R.string.settings_backup_title])
    assertEquals(Panel.DISK, index[R.string.hdd_title])
    assertEquals(Panel.PROFILES, index[R.string.exp_profiles])
    assertEquals(Panel.CLOUD, index[R.string.state_cloud_title])
  }

  @Test fun hiddenSearchResultsResolveToTheirControllerWithoutChangingPreferences() {
    val off = ExperienceOptions()
    val on = ExperienceOptions(mapOf(ExperienceSetting.DYNAMIC to 1, ExperienceSetting.AUTO_PERFORMANCE to 1))
    val target = SettingsEntry(R.string.renderer_dynamic_target, SettingsCategory.GRAPHICS)
    val profile = SettingsEntry(R.string.extra_profile, SettingsCategory.GRAPHICS)
    assertEquals(R.string.renderer_dynamic, target.searchDestination(off).title)
    assertSame(target, target.searchDestination(on))
    assertSame(profile, profile.searchDestination(off))
    assertEquals(R.string.exp_auto_performance, profile.searchDestination(on).title)
    assertTrue(off.values.isEmpty())
  }
}
