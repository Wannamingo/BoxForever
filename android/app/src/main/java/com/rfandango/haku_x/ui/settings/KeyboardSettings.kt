package com.rfandango.haku_x.ui.settings

import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.Binding
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.KeyboardBindings
import com.rfandango.haku_x.data.VirtualPadButton
import com.rfandango.haku_x.input.InputCapture
import com.rfandango.haku_x.input.KeyboardPad
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.controllers.INPUT_NAMES

@Composable
internal fun KeyboardSettings(game: GameOverrides? = null, onGameChanged: (Boolean) -> Unit = {}) {
  val context = LocalContext.current
  val store = remember(context) { KeyboardBindings(context) }
  var global by remember(store) { mutableStateOf(store.load()) }
  var local by remember(game) { mutableStateOf(game?.keyboardBindings.orEmpty()) }
  val bindings = remember(global, local) { KeyboardPad.effectiveBindings(global, local) }
  var capturing by remember { mutableStateOf<Int?>(null) }
  var failed by remember { mutableStateOf(false) }

  fun save(updated: Map<Int, VirtualPadButton>) {
    failed = if (game == null) runCatching { store.save(updated) }.isFailure
      else !game.saveKeyboardBindings(updated)
    if (!failed) {
      if (game == null) global = updated else {
        local = updated
        onGameChanged(updated.isNotEmpty())
      }
    }
    capturing = null
  }

  val action = capturing
  if (action != null) DisposableEffect(action) {
    var pending: VirtualPadButton? = null
    val keyboardOnly = action < 0
    fun assign(source: VirtualPadButton) {
      val old = bindings.getValue(action)
      val swapped = bindings.entries.firstOrNull { (code, key) -> code != action && key == source }?.key
      val next = (if (game == null) global else local).toMutableMap()
      if (swapped != null) {
        val oldIsKeyboard = old.binding is Binding.Key && (old.device == null || old.device == source.device)
        next[swapped] = if (swapped >= 0 || oldIsKeyboard) old else VirtualPadButton(null)
      }
      next[action] = source
      save(next)
    }
    val listener: (android.view.InputEvent) -> Boolean = { input ->
      when (input) {
        is KeyEvent -> {
          val source = if (!keyboardOnly || KeyboardPad.isKeyboard(input)) KeyboardPad.source(input) else null
          if (source != null) {
            if (input.action == ACTION_DOWN && input.repeatCount == 0) pending = source
            if (input.action == ACTION_UP && !input.isCanceled && source == pending) assign(source)
          }
          source != null
        }
        is MotionEvent -> {
          if (!keyboardOnly) KeyboardPad.axisSource(input)?.let(::assign)
          input.isFromSource(InputDevice.SOURCE_JOYSTICK)
        }
        else -> false
      }
    }
    InputCapture.listener = listener
    onDispose { if (InputCapture.listener === listener) InputCapture.listener = null }
  }

  SettingsTarget(R.string.keyboard_controls_title) {
    Hint(stringResource(if (game == null) R.string.keyboard_controls_customize else R.string.keyboard_controls_inherit))
  }
  if (failed) Text(stringResource(R.string.extra_save_failed))
  for (code in KeyboardPad.actions) {
    if (code == KEYCODE_ESCAPE) {
      Text(stringResource(R.string.keyboard_controls_hotkeys),
        style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
    }
    val key = bindings.getValue(code)
    val binding = key.binding
    val shortcut = KeyboardPad.shortcuts[code]
    val label = when (code) {
      KEYCODE_ESCAPE -> stringResource(R.string.keyboard_controls_pause)
      KEYCODE_W -> stringResource(R.string.xinput_ls_y) + " ↑"
      KEYCODE_S -> stringResource(R.string.xinput_ls_y) + " ↓"
      KEYCODE_A -> stringResource(R.string.xinput_ls_x) + " ←"
      KEYCODE_D -> stringResource(R.string.xinput_ls_x) + " →"
      KEYCODE_I -> stringResource(R.string.xinput_rs_y) + " ↑"
      KEYCODE_K -> stringResource(R.string.xinput_rs_y) + " ↓"
      KEYCODE_J -> stringResource(R.string.xinput_rs_x) + " ←"
      KEYCODE_L -> stringResource(R.string.xinput_rs_x) + " →"
      else -> stringResource(shortcut?.let(::hotkeyLabel) ?: INPUT_NAMES.getValue(KeyboardPad.buttons.getValue(code)))
    }
    ListItem(
      headlineContent = { Text(label) },
      supportingContent = {
        Text(when {
          action == code -> stringResource(if (code < 0) R.string.keyboard_controls_press_key else R.string.keyboard_controls_press)
          binding == null -> "—"
          else -> {
            val device = key.device?.let { descriptor ->
              InputDevice.getDeviceIds().asSequence().firstNotNullOfOrNull { id ->
                InputDevice.getDevice(id)?.takeIf { it.descriptor == descriptor }?.name
              } ?: stringResource(R.string.keyboard_controls_external)
            }
            listOfNotNull(Controllers.label(binding), device).joinToString(" · ")
          }
        })
      },
      trailingContent = if (action == code) {
        { TextButton(onClick = { capturing = null }) { Text(stringResource(android.R.string.cancel)) } }
      } else if (binding != null) {
        { com.rfandango.haku_x.ui.common.DeleteButton(onClick = {
          save((if (game == null) global else local) + (code to VirtualPadButton(null)))
        }) }
      } else null,
      modifier = Modifier.centerAction { capturing = code },
    )
  }
  TextButton(onClick = { save(emptyMap()) }) {
    Text(stringResource(if (game == null) R.string.controllers_reset else R.string.keyboard_controls_reset_game))
  }
}
