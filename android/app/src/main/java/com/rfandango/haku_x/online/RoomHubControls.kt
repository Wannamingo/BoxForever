package com.rfandango.haku_x.online

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ui.common.ChoiceDialog

internal enum class RoomHubTab(val label: Int) {
  BROWSE(R.string.online_hub_browse), JOIN(R.string.online_hub_join), CREATE(R.string.online_hub_create),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomHubTabs(current: RoomHubTab, enabled: Boolean, onFriends: (() -> Unit)?,
  pendingFriends: Int, onSelect: (RoomHubTab) -> Unit) {
  FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    RoomHubTab.entries.forEach { tab ->
      FilterChip(selected = current == tab, onClick = { if (current != tab) onSelect(tab) },
        enabled = enabled, label = { Text(stringResource(tab.label)) })
    }
    if (onFriends != null) FilterChip(selected = false, enabled = enabled, onClick = onFriends, label = {
      Text(if (pendingFriends > 0) stringResource(R.string.online_friends_pending, pendingFriends)
        else stringResource(R.string.online_friends))
    })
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
private val regions = mapOf(
  null to R.string.online_catalog_lang_any,
  "africa" to R.string.online_region_africa,
  "asia" to R.string.online_region_asia,
  "europe" to R.string.online_region_europe,
  "north_america" to R.string.online_region_north_america,
  "oceania" to R.string.online_region_oceania,
  "south_america" to R.string.online_region_south_america,
)

internal val discordInvite = Regex("""https://(?:discord\.gg/|discord\.com/invite/)[a-zA-Z0-9_-]{1,64}""")

@Composable
internal fun RoomRegionPicker(region: String?, enabled: Boolean, onSelect: (String?) -> Unit) {
  var picking by remember { mutableStateOf(false) }
  val label = stringResource(regions.getValue(region))
  TextButton(enabled = enabled, onClick = { picking = true }) {
    Text(stringResource(R.string.online_room_region_value, label))
  }
  if (picking) {
    val labels = regions.map { (key, title) -> key.orEmpty() to stringResource(title) }
    ChoiceDialog(title = stringResource(R.string.online_room_region), options = labels, current = region.orEmpty(),
      onPick = { picking = false; onSelect(it.ifEmpty { null }) }, onDismiss = { picking = false })
  }
}

@Composable
internal fun RoomSocialDetails(region: String?, discord: String?, enabled: Boolean) {
  regions[region]?.takeIf { region != null }?.let {
    Text(stringResource(R.string.online_room_region_value, stringResource(it)),
      style = MaterialTheme.typography.bodySmall)
  }
  discord?.takeIf(discordInvite::matches)?.let { url ->
    val handler = LocalUriHandler.current
    TextButton(enabled = enabled, onClick = { runCatching { handler.openUri(url) } }) {
      Text(stringResource(R.string.online_room_discord_open))
    }
  }
}

@Composable
internal fun RoomPasswordField(
  value: String, enabled: Boolean, optional: Boolean, label: Int? = null, onChange: (String) -> Unit,
) {
  OutlinedTextField(value, { if (it.codePointCount(0, it.length) <= 64 && it.none(Char::isISOControl)) onChange(it) },
    label = { Text(stringResource(label ?: if (optional) R.string.online_room_password_optional else R.string.online_room_password)) },
    enabled = enabled, singleLine = true, visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
}
