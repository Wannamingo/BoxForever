package com.rfandango.haku_x.ui.controllers

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.GamePadProfiles
import com.rfandango.haku_x.ui.common.ActionItem
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.EmptyText
import com.rfandango.haku_x.ui.common.SwitchItem
import com.rfandango.haku_x.ui.settings.SettingsTarget

@Composable
internal fun GamePadProfileSection(game: GameOverrides, onMap: (Int) -> Unit) {
  var profiles by remember(game) { mutableStateOf(game.padProfiles) }
  LifecycleResumeEffect(game.game) {
    profiles = game.padProfiles
    onPauseOrDispose {}
  }
  val devices = rememberControllers()
  var reset by remember(game) { mutableStateOf(false) }

  fun update(value: GamePadProfiles) {
    game.padProfiles = value
    profiles = value
  }

  SettingsTarget(R.string.game_pad_profiles) {
    Column {
      SwitchItem(stringResource(R.string.game_pad_profiles), stringResource(R.string.game_pad_profiles_desc),
        profiles.enabled) { update(profiles.copy(enabled = it)) }
      if (profiles.enabled) {
        if (devices.isEmpty()) EmptyText(stringResource(R.string.controllers_none))
        for (device in devices) {
          val custom = Controllers.unitKey(device) in profiles.mappings
          ActionItem(device.name.orEmpty(), stringResource(
            if (custom) R.string.game_pad_this_game else R.string.game_pad_global), null) { onMap(device.id) }
        }
      }
      if (profiles.mappings.isNotEmpty()) {
        ActionItem(stringResource(R.string.game_pad_reset), stringResource(R.string.game_pad_reset_desc), null) {
          reset = true
        }
      }
    }
  }
  if (reset) ConfirmDialog(
    title = stringResource(R.string.game_pad_reset),
    text = stringResource(R.string.game_pad_reset_desc),
    confirm = stringResource(R.string.game_settings_reset),
    onConfirm = { update(GamePadProfiles()); reset = false },
    onDismiss = { reset = false },
  )
}
