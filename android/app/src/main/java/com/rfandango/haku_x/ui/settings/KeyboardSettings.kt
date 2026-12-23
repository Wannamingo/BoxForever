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
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.KeyboardBindings
import com.rfandango.haku_x.data.VirtualPadButton
import com.rfandango.haku_x.input.InputCapture
import com.rfandango.haku_x.input.KeyboardPad
import com.rfandango.haku_x.ui.controllers.INPUT_NAMES

@Composable
internal fun KeyboardSettings() {
  val context = LocalContext.current
  val store = remember(context) { KeyboardBindings(context) }
  var bindings by remember(store) { mutableStateOf(store.load()) }
  var expanded by remember { mutableStateOf(false) }
  var capturing by remember { mutableStateOf<Int?>(null) }
  var failed by remember { mutableStateOf(false) }

  fun save(updated: Map<Int, VirtualPadButton>) {
    failed = runCatching { store.save(updated) }.isFailure
    if (!failed) bindings = updated
    capturing = null
  }

  val action = capturing
  if (action != null) DisposableEffect(action) {
    var pending: VirtualPadButton? = null
    fun assign(source: VirtualPadButton) {
      val old = bindings[action] ?: VirtualPadButton(action)
      val swapped = KeyboardPad.actions.firstOrNull {
        it != action && (bindings[it] ?: VirtualPadButton(it)) == source
      }
      val next = bindings.toMutableMap()
      if (swapped != null) next[swapped] = old
      next[action] = source
      save(next)
    }
    val listener: (android.view.InputEvent) -> Boolean = { input ->
      when (input) {
        is KeyEvent -> {
          val source = KeyboardPad.source(input)
          if (source != null) {
            if (input.action == ACTION_DOWN && input.repeatCount == 0) pending = source
            if (input.action == ACTION_UP && !input.isCanceled && source == pending) assign(source)
          }
          source != null
        }
        is MotionEvent -> {
          KeyboardPad.axisSource(input)?.let(::assign)
          input.isFromSource(InputDevice.SOURCE_JOYSTICK)
        }
        else -> false
      }
    }
    InputCapture.listener = listener
    onDispose { if (InputCapture.listener === listener) InputCapture.listener = null }
  }

  SettingsTarget(R.string.keyboard_controls_title) {
    ListItem(
      headlineContent = { Text(stringResource(R.string.keyboard_controls_title)) },
      supportingContent = { Text(stringResource(R.string.keyboard_controls_customize)) },
      modifier = Modifier.centerAction { expanded = !expanded; capturing = null },
    )
  }
  if (!expanded) return
  if (failed) Text(stringResource(R.string.extra_save_failed))
  for (code in KeyboardPad.actions) {
    val key = bindings[code] ?: VirtualPadButton(code)
    val binding = key.binding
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
      else -> stringResource(INPUT_NAMES.getValue(KeyboardPad.buttons.getValue(code)))
    }
    ListItem(
      headlineContent = { Text(label) },
      supportingContent = {
        Text(when {
          action == code -> stringResource(R.string.keyboard_controls_press)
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
          save(bindings + (code to VirtualPadButton(null)))
        }) }
      } else null,
      modifier = Modifier.centerAction { capturing = code },
    )
  }
  TextButton(onClick = { save(emptyMap()) }) { Text(stringResource(R.string.controllers_reset)) }
}
