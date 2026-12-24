package com.rfandango.haku_x.online

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R

private val languageLabels = mapOf(
  "en" to R.string.online_catalog_lang_en,
  "ru" to R.string.online_catalog_lang_ru,
  "es" to R.string.online_catalog_lang_es,
  "pt" to R.string.online_catalog_lang_pt,
)
internal val catalogLanguages get() = languageLabels.keys

private val voiceLabels = mapOf(
  "optional" to R.string.online_catalog_voice_optional,
  "expected" to R.string.online_catalog_voice_expected,
)

private val unavailableJoinFailures = setOf(
  "room_full", "public_room_unavailable", "admission_denied", "already_in_other_room",
  "missing_game", "local_disc_required", "incompatible_edition", "unsupported_profile",
  "incompatible_title_update", "incompatible_mods", "game_running",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomCatalogContent(
  page: CatalogPage?,
  profile: RoomProfile,
  query: String,
  enabled: Boolean,
  language: String?,
  voice: String?,
  voiceAvailable: Boolean,
  joinFailure: Pair<String, String>?,
  onQuery: (String) -> Unit,
  onLanguage: (String?) -> Unit,
  onVoice: (String?) -> Unit,
  onRefresh: () -> Unit,
  onJoin: (CatalogRoom) -> Unit,
) {
  var hideFull by rememberSaveable { mutableStateOf(false) }
  OutlinedTextField(
    value = query, onValueChange = { onQuery(it.take(100)) },
    label = { Text(stringResource(R.string.online_hub_search)) }, singleLine = true,
    modifier = Modifier.fillMaxWidth(),
  )
  FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    RoomLanguageFilter(language, enabled, onLanguage)
    FilterChip(selected = hideFull, onClick = { hideFull = !hideFull },
      label = { Text(stringResource(R.string.online_catalog_hide_full)) })
    if (voiceAvailable) CatalogFilter(R.string.online_catalog_voice_filter, voiceLabels, voice, enabled, onVoice)
    TextButton(enabled = enabled, onClick = onRefresh) { Text(stringResource(R.string.online_catalog_refresh)) }
  }
  if (page != null) {
    val visible = remember(page, query, hideFull) {
      page.rooms.matchingRoomQuery(query).filter { !hideFull || it.players < it.capacity }
    }
    if (visible.isEmpty()) Text(stringResource(
      if (page.rooms.isEmpty()) R.string.online_hub_no_rooms else R.string.online_hub_no_matches))
    visible.forEach { room ->
      val reason = room.unavailableReason ?: "room_full".takeIf { room.players >= room.capacity }
      val failure = joinFailure?.takeIf { it.first == room.id }?.second
      val blocked = reason != null || failure in unavailableJoinFailures
      Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
          Text(room.name, style = MaterialTheme.typography.titleSmall)
          Text(profileLabel(room.profile ?: profile), style = MaterialTheme.typography.bodySmall)
          Text(stringResource(R.string.online_hub_room_host, room.owner),
            style = MaterialTheme.typography.bodySmall)
          room.description?.let { Text(it, maxLines = 4, overflow = TextOverflow.Ellipsis) }
          RoomSocialDetails(room.region, room.discord, enabled)
          if (room.requiresPassword) Text(stringResource(R.string.online_room_password_required))
          if (!(room.profile ?: profile).xboxLive) Text(stringResource(R.string.online_catalog_latency_pending),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          Text(stringResource(R.string.online_room_players, room.players, room.capacity))
          Text(stringResource(R.string.online_catalog_room_language,
            stringResource(languageLabels[room.language] ?: R.string.online_catalog_lang_any)))
          Text(stringResource(voiceLabels[room.voice] ?: R.string.online_catalog_voice_unavailable))
          (reason ?: failure)?.let {
            Text(stringResource(roomError(it)), color = MaterialTheme.colorScheme.error)
          }
          TextButton(enabled = enabled && !blocked, onClick = { onJoin(room) }) {
            Text(stringResource(R.string.online_room_join))
          }
        }
      }
    }
    if (page.more) Text(stringResource(R.string.online_catalog_more))
  }
}

internal fun List<CatalogRoom>.matchingRoomQuery(query: String): List<CatalogRoom> {
  val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
  return filter { room ->
    terms.all { room.name.contains(it, ignoreCase = true) || room.owner.contains(it, ignoreCase = true) ||
      room.description?.contains(it, ignoreCase = true) == true }
  }
}

@Composable
internal fun RoomLanguageFilter(language: String?, enabled: Boolean, onSelect: (String?) -> Unit) {
  CatalogFilter(R.string.online_catalog_language_filter, languageLabels, language, enabled, onSelect)
}

@Composable
private fun CatalogFilter(
  label: Int,
  options: Map<String, Int>,
  selection: String?,
  enabled: Boolean,
  onSelect: (String?) -> Unit,
) {
  var expanded by remember { mutableStateOf(false) }
  Box {
    TextButton(enabled = enabled, onClick = { expanded = true }) {
      Text(stringResource(R.string.online_catalog_setting, stringResource(label),
        stringResource(options[selection] ?: R.string.online_catalog_all)))
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      DropdownMenuItem(text = { Text(stringResource(R.string.online_catalog_all)) }, onClick = {
        expanded = false
        if (selection != null) onSelect(null)
      })
      options.forEach { (key, title) ->
        DropdownMenuItem(text = { Text(stringResource(title)) }, onClick = {
          expanded = false
          if (selection != key) onSelect(key)
        })
      }
    }
  }
}
