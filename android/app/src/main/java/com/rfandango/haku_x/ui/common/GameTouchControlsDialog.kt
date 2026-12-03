package com.rfandango.haku_x.ui.common

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.RacingBindings
import com.rfandango.haku_x.data.TouchControlProfile

@Composable
internal fun GameTouchControlsDialog(
  overrides: GameOverrides,
  profile: TouchControlProfile,
  onProfileChanged: (TouchControlProfile) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val game = overrides.game
  var choosingProfile by remember(game) { mutableStateOf(false) }
  var steering by remember(game) { mutableStateOf(overrides.racingSteering) }
  var gyro by remember(game) { mutableStateOf(overrides.racingGyro) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.settings_section_controls)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        ActionItem(stringResource(R.string.game_touch_profile), stringResource(profile.labelRes), null) {
          choosingProfile = true
        }
        if (profile == TouchControlProfile.RACING) {
          RacingSteeringAction(steering) { mode ->
            if (overrides.saveRacingSteering(mode)) steering = mode
            else Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
          }
          RacingGyroAction(gyro) { enabled ->
            if (overrides.saveRacingGyro(enabled)) gyro = enabled
            else Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
          }
          RacingBindingsAction(overrides)
        }
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
  )
  if (choosingProfile) TouchProfileDialog(game, profile, onPick = { chosen ->
    if (overrides.saveTouchProfile(chosen)) {
      onProfileChanged(chosen)
      choosingProfile = false
    } else {
      Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
    }
  }, onDismiss = { choosingProfile = false })
}

@Composable
internal fun RacingBindingsAction(overrides: GameOverrides, onSaved: (RacingBindings) -> Unit = {}) {
  var editing by remember(overrides.game) { mutableStateOf(false) }
  ActionItem(stringResource(R.string.game_racing_bindings), null, null) { editing = true }
  if (editing) RacingBindingsEditor(overrides, onSaved = { saved ->
    onSaved(saved)
    editing = false
  }, onDismiss = { editing = false })
}

@Composable
private fun RacingBindingsEditor(
  overrides: GameOverrides,
  onSaved: (RacingBindings) -> Unit,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val original = remember(overrides.game) { overrides.racingBindings }
  var draft by remember(overrides.game) { mutableStateOf(original) }
  var selected by remember(overrides.game) { mutableStateOf<Button?>(null) }
  val burnout = TouchControlProfile.usesBurnoutRacingLabels(overrides.game)

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.game_racing_bindings)) },
    text = {
      Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.game_racing_bindings_hint))
        for (source in RacingBindings.sources) {
          ActionItem(racingButtonName(source, burnout), draft[source].label, null) { selected = source }
        }
        ActionItem(stringResource(R.string.game_racing_bindings_reset), null, null,
          enabled = draft != RacingBindings.DEFAULT) { draft = RacingBindings.DEFAULT }
      }
    },
    confirmButton = {
      TextButton(enabled = draft != original, onClick = {
        if (overrides.saveRacingBindings(draft)) onSaved(draft)
        else Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
      }) { Text(stringResource(R.string.game_racing_bindings_save)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
  )
  selected?.let { source ->
    ChoiceDialog(
      title = racingButtonName(source, burnout),
      options = RacingBindings.targets.map { it to it.label },
      current = draft[source],
      onPick = { target -> draft = draft.withButton(source, target); selected = null },
      onDismiss = { selected = null },
    )
  }
}

@Composable
private fun racingButtonName(button: Button, burnout: Boolean): String {
  val name = when (button) {
    Button.RIGHT_TRIGGER -> R.string.game_racing_accelerate
    Button.LEFT_TRIGGER -> R.string.game_racing_brake
    Button.A -> R.string.game_racing_boost.takeIf { burnout }
    Button.B -> R.string.game_racing_crashbreaker.takeIf { burnout }
    Button.X -> R.string.game_racing_look_back.takeIf { burnout }
    Button.Y -> R.string.game_racing_change_view.takeIf { burnout }
    else -> null
  }
  return name?.let { stringResource(it) } ?: button.label
}
