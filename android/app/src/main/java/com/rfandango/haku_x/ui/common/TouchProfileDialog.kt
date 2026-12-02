package com.rfandango.haku_x.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.input.GameGyroscope

internal val TouchControlProfile.labelRes: Int
  get() = when (this) {
    TouchControlProfile.CLASSIC -> R.string.game_touch_classic
    TouchControlProfile.SHOOTER -> R.string.game_touch_shooter
    TouchControlProfile.RACING -> R.string.game_touch_racing
  }

internal val RacingSteering.labelRes: Int
  get() = when (this) {
    RacingSteering.WHEEL -> R.string.game_racing_wheel
    RacingSteering.ARROWS -> R.string.game_racing_arrows
  }

@Composable
internal fun RacingSteeringAction(mode: RacingSteering, change: (RacingSteering) -> Unit) {
  var choosing by remember { mutableStateOf(false) }
  ActionItem(stringResource(R.string.game_racing_steering), stringResource(mode.labelRes), null) { choosing = true }
  if (choosing) ChoiceDialog(
    title = stringResource(R.string.game_racing_steering),
    options = RacingSteering.entries.map { it to stringResource(it.labelRes) },
    current = mode,
    onPick = { change(it); choosing = false },
    onDismiss = { choosing = false },
  )
}

@Composable
internal fun RacingGyroAction(enabled: Boolean, change: (Boolean) -> Unit) {
  val context = LocalContext.current
  val supported = remember(context) { GameGyroscope.supported(context) }
  val state = when {
    !supported -> R.string.game_gyro_unavailable
    enabled -> R.string.game_settings_on
    else -> R.string.game_settings_off
  }
  ActionItem(stringResource(R.string.game_racing_gyro), stringResource(state), null,
    enabled = supported) { change(!enabled) }
}

@Composable
internal fun TouchProfileDialog(
  game: String,
  current: TouchControlProfile,
  onPick: (TouchControlProfile) -> Unit,
  onDismiss: () -> Unit,
) = ChoiceDialog(
  title = stringResource(R.string.game_touch_profile),
  options = TouchControlProfile.availableForGame(game).map { it to stringResource(it.labelRes) },
  current = current,
  onPick = onPick,
  onDismiss = onDismiss,
)
