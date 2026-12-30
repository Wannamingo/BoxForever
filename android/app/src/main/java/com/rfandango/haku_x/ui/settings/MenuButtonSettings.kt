package com.rfandango.haku_x.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.*
import com.rfandango.haku_x.ui.common.ChoiceDialog
import com.rfandango.haku_x.ui.common.Hint
import com.rfandango.haku_x.ui.common.SwitchItem

internal val menuModes = listOf(R.string.menu_mode_auto, R.string.menu_mode_always,
  R.string.menu_mode_timed, R.string.menu_mode_hidden)

@Composable
internal fun menuTimeoutLabel(index: Int) = stringResource(R.string.menu_seconds, MenuPolicy.seconds[index])

@Composable
internal fun MenuButtonSettings(store: ExperienceStore, game: String?) {
  val context = LocalContext.current
  var revision by remember(game) { mutableIntStateOf(0) }
  val options = remember(game, revision) { store.effective(game) }
  val own = remember(game, revision) { store.own(game) }
  var picker by remember { mutableStateOf<ExperienceSetting?>(null) }
  var verify by remember { mutableStateOf(false) }
  fun set(field: ExperienceSetting, value: Int?) {
    runCatching { store.set(field, value, game) }
      .onSuccess { revision++ }
      .onFailure { Toast.makeText(context, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
  }
  SettingsGroup(true) {
    SettingsTarget(R.string.menu_button_title) { Hint(stringResource(R.string.menu_hint)) }
    for (field in MenuPolicy.fields) key(field) {
      val value = options[field]
      val title = stringResource(experienceLabel(field))
      val inherited = if (game != null && field !in own) stringResource(R.string.exp_inherited) else null
      SettingsTarget(experienceLabel(field)) {
        when (field) {
          ExperienceSetting.MENU_MODE, ExperienceSetting.MENU_TIMEOUT -> {
            val label = if (field == ExperienceSetting.MENU_MODE) stringResource(menuModes[value])
              else menuTimeoutLabel(value)
            val focus = remember { FocusRequester() }
            val open = { picker = field }
            ListItem(headlineContent = { Text(title) },
              supportingContent = { Text(listOfNotNull(inherited, label).joinToString(" · ")) },
              modifier = Modifier.settingsActionFocus(focus, open).clickable(onClick = open))
          }
          ExperienceSetting.MENU_GESTURE -> SwitchItem(title,
            listOfNotNull(inherited, stringResource(R.string.menu_gesture_note)).joinToString(" · "),
            value == 1) { set(field, if (it) 1 else 0) }
          else -> IntSettingSlider(title, value, field.minimum..field.maximum,
            label = { "$it%" }, note = inherited, step = 5, onChange = { set(field, it) })
        }
      }
      if (field == ExperienceSetting.MENU_MODE) {
        Hint(stringResource(when (MenuPolicy.Mode.entries[value]) {
          MenuPolicy.Mode.AUTO -> R.string.menu_auto_note
          MenuPolicy.Mode.ALWAYS -> R.string.menu_always_note
          MenuPolicy.Mode.TIMED -> R.string.menu_timed_note
          MenuPolicy.Mode.HIDDEN -> R.string.menu_hidden_note
        }))
      }
      if (field in own && (game != null || field == ExperienceSetting.MENU_OPACITY)) {
        TextButton(onClick = { set(field, null) }) {
          Text(stringResource(if (game != null) R.string.extra_picture_use_global_value else R.string.menu_layout_opacity))
        }
      }
    }
  }
  picker?.let { field ->
    val choices = if (field == ExperienceSetting.MENU_MODE) menuModes.mapIndexed { i, id -> i to stringResource(id) }
      else MenuPolicy.seconds.indices.map { it to menuTimeoutLabel(it) }
    ChoiceDialog(title = stringResource(experienceLabel(field)), options = choices, current = options[field],
      onPick = { index ->
        picker = null
        if (field == ExperienceSetting.MENU_MODE && index == MenuPolicy.Mode.HIDDEN.ordinal) verify = true
        else set(field, index)
      }, onDismiss = { picker = null })
  }
  if (verify) {
    val code = remember(game) { store.hotkeys(game).getValue(HotkeyAction.MENU) }
    AlertDialog(onDismissRequest = { verify = false },
      title = { Text(stringResource(R.string.menu_verify)) },
      text = { Text(stringResource(R.string.menu_verify_note,
        if (code == 0) stringResource(R.string.exp_unassigned) else shortcutLabel(code))) },
      confirmButton = { TextButton(onClick = {
        set(ExperienceSetting.MENU_MODE, MenuPolicy.Mode.HIDDEN.ordinal)
        verify = false
      }) { Text(stringResource(R.string.menu_verify_play)) } },
      dismissButton = { TextButton(onClick = { verify = false }) { Text(stringResource(android.R.string.cancel)) } })
  }
}
