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
import androidx.compose.ui.res.stringResource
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomCatalogContent(
  page: CatalogPage?,
  query: String,
  enabled: Boolean,
  language: String?,
  voice: String?,
  voiceAvailable: Boolean,
  onQuery: (String) -> Unit,
  onLanguage: (String?) -> Unit,
  onVoice: (String?) -> Unit,
  onRefresh: () -> Unit,
  onJoin: (CatalogRoom) -> Unit,
) {
  OutlinedTextField(
    value = query, onValueChange = { onQuery(it.take(100)) },
    label = { Text(stringResource(R.string.online_hub_search)) }, singleLine = true,
    modifier = Modifier.fillMaxWidth(),
  )
  FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    RoomLanguageFilter(language, enabled, onLanguage)
    if (voiceAvailable) CatalogFilter(R.string.online_catalog_voice_filter, voiceLabels, voice, enabled, onVoice)
    TextButton(enabled = enabled, onClick = onRefresh) { Text(stringResource(R.string.online_catalog_refresh)) }
  }
  if (page != null) {
    val visible = remember(page, query) { page.rooms.matchingRoomQuery(query) }
    if (visible.isEmpty()) Text(stringResource(
      if (page.rooms.isEmpty()) R.string.online_hub_no_rooms else R.string.online_hub_no_matches))
    visible.forEach { room ->
      Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
          Text(room.name, style = MaterialTheme.typography.titleSmall)
          Text(stringResource(R.string.online_hub_room_host, room.owner),
            style = MaterialTheme.typography.bodySmall)
          Text(stringResource(R.string.online_room_players, room.players, room.capacity))
          Text(stringResource(R.string.online_catalog_room_language,
            stringResource(languageLabels[room.language] ?: R.string.online_catalog_lang_any)))
          Text(stringResource(voiceLabels[room.voice] ?: R.string.online_catalog_voice_unavailable))
          TextButton(enabled = enabled, onClick = { onJoin(room) }) { Text(stringResource(R.string.online_room_join)) }
        }
      }
    }
    if (visible.isNotEmpty()) Text(stringResource(R.string.online_catalog_latency_pending),
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (page.more) Text(stringResource(R.string.online_catalog_more))
  }
}

internal fun List<CatalogRoom>.matchingRoomQuery(query: String): List<CatalogRoom> {
  val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
  return filter { room ->
    terms.all { room.name.contains(it, ignoreCase = true) || room.owner.contains(it, ignoreCase = true) }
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
