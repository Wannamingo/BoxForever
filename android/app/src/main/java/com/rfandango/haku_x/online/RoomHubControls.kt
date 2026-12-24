package com.rfandango.haku_x.online

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ui.common.ChoiceDialog

internal enum class RoomHubTab(val label: Int) {
  BROWSE(R.string.online_hub_browse), JOIN(R.string.online_hub_join), CREATE(R.string.online_hub_create),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomHubTabs(current: RoomHubTab, enabled: Boolean, onSelect: (RoomHubTab) -> Unit) {
  FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    RoomHubTab.entries.forEach { tab ->
      FilterChip(selected = current == tab, onClick = { if (current != tab) onSelect(tab) },
        enabled = enabled, label = { Text(stringResource(tab.label)) })
    }
  }
}

@Composable
internal fun RoomHubProfilePicker(
  profile: RoomProfile, profiles: List<RoomProfile>, enabled: Boolean, onSelect: (RoomProfile) -> Unit,
) {
  var picking by remember { mutableStateOf(false) }
  if (profiles.size > 1) {
    TextButton(enabled = enabled, onClick = { picking = true }) {
      Text(stringResource(R.string.online_hub_game, profileLabel(profile)))
    }
    if (picking) ChoiceDialog(
      title = stringResource(R.string.online_hub_game_choice),
      options = profiles.map { it to profileLabel(it) },
      current = profile,
      onPick = { picking = false; onSelect(it) },
      onDismiss = { picking = false },
    )
  } else {
    Text(stringResource(R.string.online_hub_game, profileLabel(profile)))
  }
}

@Composable
internal fun profileLabel(profile: RoomProfile): String {
  val mode = if (profile.xboxLive) R.string.online_mode_xbox_live else R.string.online_mode_system_link
  return "${profile.title} · ${profile.edition} · ${stringResource(mode)}"
}

@Composable
internal fun RoomDescriptionField(value: String, enabled: Boolean, onChange: (String) -> Unit) {
  OutlinedTextField(
    value = value, onValueChange = { if (it.codePointCount(0, it.length) <= 240) onChange(it) },
    label = { Text(stringResource(R.string.online_hub_description)) },
    enabled = enabled, minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth(),
  )
}
