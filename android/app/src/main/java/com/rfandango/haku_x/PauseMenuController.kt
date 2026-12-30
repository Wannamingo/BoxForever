package com.rfandango.haku_x

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeGetFrameShown
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeSlangAvailable
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeStatesAvailable
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.CompatibilityWebReport
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.GameSettingsProvider
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.data.SlangPresets
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.input.GameGyroscope
import com.rfandango.haku_x.ui.PauseActionId
import com.rfandango.haku_x.ui.PauseMenu
import com.rfandango.haku_x.ui.common.labelRes
import com.rfandango.haku_x.ui.settings.SettingsCategory

/** The menu is built from a snapshot. All dialogs participate in the same pause count. */
internal class PauseMenuController(
  private val activity: NativeCoreActivity,
  private val syncPause: () -> Unit,
  private val execute: (PauseActionId) -> Unit,
) {
  data class State(
    val game: String, val dashboard: Boolean, val launchedExternally: Boolean,
    val shown: Boolean, val frameGenerationEnabled: Boolean, val hasLayout: Boolean,
    val touchLightGun: Boolean, val touchControlProfile: TouchControlProfile,
    val racingSteering: RacingSteering, val racingGyro: Boolean,
    val replayEnabled: Boolean, val canRecenter: Boolean, val hasCheats: Boolean,
    val liveSubtitles: Boolean, val aspect: String, val volume: Int, val fpsOn: Boolean, val sessionTouch: Boolean,
  )

  private val dialogs = PauseDialogs(syncPause)
  val menuDialogs get() = dialogs.count

  fun dialog(b: AlertDialog.Builder, cleanup: () -> Unit = {}): AlertDialog {
    val dismiss = dialogs.open(cleanup)
    try {
      return b.setOnDismissListener { dismiss() }.show()
    } catch (failure: RuntimeException) {
      dismiss()
      throw failure
    }
  }

  fun show(state: State, room: RoomSession, saves: SaveStateController) = with(activity) {
    with(state) {
      /* savestates: push-buffer mode only (native/state) */
      val states = nativeStatesAvailable()
      val exit = if (launchedExternally) R.string.overlay_menu_exit_frontend else R.string.overlay_menu_exit
      val items = mutableListOf<PauseMenu.Action>()
      fun item(id: PauseActionId, label: Int, run: () -> Unit = { execute(id) }) {
        items += PauseMenu.Action(id, getString(label), run)
      }

      item(PauseActionId.RESUME, R.string.overlay_menu_resume) {}
      if (!dashboard) item(PauseActionId.GRAPHICS, R.string.graphics327)
      if (states && !room.active) {
        item(PauseActionId.QUICK_SAVE,R.string.exp_key_save) { saves.quick(true) }
        item(PauseActionId.QUICK_LOAD,R.string.exp_key_load) { saves.quick(false) }
        item(PauseActionId.RECOVERY,R.string.recovery327) { saves.recovery() }
      }
      item(PauseActionId.EXIT, exit)
      room.addActions(::item)
      if (BuildConfig.FRAME_GENERATION_AVAILABLE && !dashboard) {
        val label = if (frameGenerationEnabled) R.string.pause_frame_generation_on
                    else R.string.pause_frame_generation_off
        item(PauseActionId.FRAME_GENERATION, label)
      }
      item(PauseActionId.FAST_FORWARD, R.string.fast_forward_menu)
      if (!dashboard) {
        item(PauseActionId.TOUCH_CAMERA, R.string.overlay_menu_look)
        if (hasLayout) {
          item(PauseActionId.RESET_GAME_LAYOUT, R.string.overlay_menu_app_layout)
        }
      }
      if (states) {
        item(PauseActionId.SAVE, R.string.overlay_menu_save_state) { saves.showSlots(save = true) }
        item(PauseActionId.LOAD, R.string.overlay_menu_load_state) { saves.showSlots(save = false) }
        item(PauseActionId.REWIND, R.string.rewind_title)
      }
      val title = getSharedPreferences(AppPrefs.NAME, Context.MODE_PRIVATE).getString("current_game_title", null)
      fun openGameSettings(section: SettingsCategory) {
        startActivity(Intent(activity, LauncherActivity::class.java).apply {
          putExtra(LauncherActivity.EXTRA_SETTINGS_GAME_KEY, game)
          putExtra(LauncherActivity.EXTRA_SETTINGS_GAME_TITLE, title)
          putExtra(LauncherActivity.EXTRA_SETTINGS_GAME_SECTION, section.name)
        })
      }
      item(PauseActionId.SETTINGS, if (dashboard) R.string.ui_pause_settings else R.string.interface_graphics) {
        openGameSettings(SettingsCategory.GRAPHICS)
      }
      if (!dashboard) item(PauseActionId.GAME_CONTROLS, R.string.ui_category_controls) {
        openGameSettings(SettingsCategory.CONTROLS)
      }
      val pins = getSharedPreferences("pause_pins", Context.MODE_PRIVATE).getStringSet("pins", emptySet()).orEmpty()
      val quick = pauseSettings(state)
      item(PauseActionId.QUICK_SETTINGS, R.string.interface_quick_settings) {}
      item(PauseActionId.FRAME_DIAGNOSTICS, R.string.frame_diag_title)
      items += quick.map {
        PauseMenu.Action(it.id, it.label, it.open, it.id == PauseActionId.TOUCH_PROFILE || it.key in pins)
      }
      if (!touchLightGun && touchControlProfile == TouchControlProfile.RACING) {
        items += PauseMenu.Action(PauseActionId.RACING_STEERING,
          getString(R.string.game_racing_steering_status, getString(racingSteering.labelRes)), { execute(PauseActionId.RACING_STEERING) })
        if (GameGyroscope.supported(activity)) {
          items += PauseMenu.Action(PauseActionId.RACING_GYRO, getString(R.string.game_racing_gyro_status,
            getString(if (racingGyro) R.string.game_settings_on else R.string.game_settings_off)), { execute(PauseActionId.RACING_GYRO) })
        }
      }
      if (replayEnabled) item(PauseActionId.SAVE_REPLAY, R.string.replay_save)
      item(PauseActionId.RESTART, R.string.game_restart)
      item(PauseActionId.EDIT_CONTROLS, R.string.overlay_menu_edit)
      item(PauseActionId.TOGGLE_CONTROLS, if (shown) R.string.overlay_menu_hide else R.string.overlay_menu_show)
      item(PauseActionId.PLAYERS, R.string.overlay_menu_controllers)
      if (canRecenter) item(PauseActionId.RECENTER, R.string.game_gyro_recenter)
      if (nativeGetFrameShown()) item(PauseActionId.PICTURE, R.string.ux_picture_preview)
      item(PauseActionId.SHADERS, R.string.shader_title)
      if (states) item(PauseActionId.CALIBRATION, R.string.cal_title)
      if (hasCheats) {
        item(PauseActionId.CHEATS, R.string.overlay_menu_cheats)
      }
      item(PauseActionId.SCREENSHOT, R.string.exp_key_screenshot)
      if (!dashboard && nativeGetFrameShown()) {
        item(PauseActionId.TRANSLATE, R.string.bf_translate)
        item(PauseActionId.AUTO_SUBTITLES, if (liveSubtitles) R.string.bf_subtitle_disable else R.string.bf_subtitle_enable)
      }
      if (Build.VERSION.SDK_INT >= 29) {
        item(PauseActionId.TOGGLE_REPLAY, if (replayEnabled) R.string.replay_disable else R.string.replay_enable)
      }
      item(PauseActionId.MOVIE_ASPECT, R.string.renderer_movie_toggle)
      item(PauseActionId.REPORT, R.string.problem_report_title)
      if (!dashboard && CompatibilityWebReport.available) {
        item(PauseActionId.COMPATIBILITY_REPORT, R.string.compatibility_web_report_title)
      }
      val panel = PauseMenu(activity, title, items)
      val dialog = this@PauseMenuController.dialog(AlertDialog.Builder(activity).setView(panel.view))
      panel.onAction = { action ->
        if (action.id == PauseActionId.QUICK_SETTINGS) showQuickSettings(quick, panel, dialog)
        else {
          action.run()
          dialog.dismiss()
        }
      }
      panel.attach(dialog)
    }
  }

  private data class PauseSetting(val key: String, val id: PauseActionId, val label: String, val open: () -> Unit)

  private fun pauseSettings(state: State): List<PauseSetting> = with(activity) {
    with(state) {
      val nextAspect = GameSettingsProvider.aspect(activity, game) ?: aspect
      val aspectLabel = getString(com.rfandango.haku_x.ui.settings.aspectLabel(aspect))
      val aspectValue = if (aspect == nextAspect) aspectLabel else
        "$aspectLabel · ${getString(R.string.ux_value_next, getString(com.rfandango.haku_x.ui.settings.aspectLabel(nextAspect)))}"
      val session = getString(R.string.interface_session)
      buildList {
        add(PauseSetting("aspect", PauseActionId.ASPECT, "${getString(R.string.settings_aspect)} · $aspectValue", { execute(PauseActionId.ASPECT) }))
        add(PauseSetting("volume", PauseActionId.VOLUME, "${getString(R.string.exp_volume)} · ${volume}% · $session", { execute(PauseActionId.VOLUME) }))
        val hud = getString(if (fpsOn) R.string.game_settings_on else R.string.game_settings_off)
        add(PauseSetting("hud", PauseActionId.HUD, "${getString(R.string.pause_hud_toggle)} · $hud", { execute(PauseActionId.HUD) }))
        if (!touchLightGun && TouchControlProfile.availableForGame(game).size > 1) {
          val scope = if (sessionTouch) " · $session" else ""
          add(PauseSetting("touch", PauseActionId.TOUCH_PROFILE,
            "${getString(R.string.game_touch_profile)} · ${getString(touchControlProfile.labelRes)}$scope", { execute(PauseActionId.TOUCH_PROFILE) }))
        }
        if (BuildConfig.SLANG_PRESETS && nativeSlangAvailable()) {
          val selected = ExperienceStore(activity).slangPreset(game)
          val value = SlangPresets(activity).find(selected)?.label
            ?: getString(if (SlangPresets.isImported(selected)) R.string.slang_missing else R.string.slang_off)
          add(PauseSetting("slang", PauseActionId.SLANG,
            "${getString(R.string.slang_choose)} · $value", { execute(PauseActionId.SLANG) }))
        }
      }
    }
  }

  private fun showQuickSettings(options: List<PauseSetting>, panel: PauseMenu, pause: AlertDialog) {
    val dialog = this.dialog(AlertDialog.Builder(activity).setTitle(R.string.interface_quick_settings)
      .setItems(options.map { it.label }.toTypedArray()) { _, index ->
        options[index].open()
        pause.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.pause_reorder) { _, _ -> panel.startEdit() })
    dialog.listView.requestFocus()
    dialog.listView.setSelection(0)
    dialog.setOnKeyListener { _, key, event ->
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            val list = dialog.listView
            val selected = list.selectedItemPosition
            if (dialog.currentFocus === list && selected >= 0) {
              list.performItemClick(list.selectedView, selected, list.getItemIdAtPosition(selected))
            } else dialog.currentFocus?.performClick()
          }
          true
        }
        KeyEvent.KEYCODE_BUTTON_B -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.cancel()
          true
        }
        else -> false
      }
    }
  }

}

/** A child dialog can open before its parent dismisses. Only the last dismissal resumes play. */
internal class PauseDialogs(private val syncPause: () -> Unit) {
  var count = 0
    private set

  fun open(cleanup: () -> Unit): () -> Unit {
    count++
    syncPause()
    var closed = false
    return {
      if (!closed) {
        closed = true
        try {
          cleanup()
        } finally {
          count--
          syncPause()
        }
      }
    }
  }
}
