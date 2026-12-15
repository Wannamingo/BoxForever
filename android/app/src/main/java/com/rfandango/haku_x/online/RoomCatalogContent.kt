package com.rfandango.haku_x.online

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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

@Composable
internal fun RoomCatalogContent(
  page: CatalogPage?,
  enabled: Boolean,
  language: String?,
  voice: String?,
  voiceAvailable: Boolean,
  roomLanguage: String,
  expectVoice: Boolean,
  onLanguage: (String?) -> Unit,
  onVoice: (String?) -> Unit,
  onRefresh: () -> Unit,
  onExpectVoice: () -> Unit,
  onWait: () -> Unit,
  onJoin: (CatalogRoom) -> Unit,
) {
  CatalogFilter(R.string.online_catalog_language_filter, languageLabels, language, enabled, onLanguage)
  if (voiceAvailable) CatalogFilter(R.string.online_catalog_voice_filter, voiceLabels, voice, enabled, onVoice)
  if (page != null) {
    if (page.rooms.isEmpty()) {
      Text(stringResource(R.string.online_catalog_empty))
      Text(stringResource(R.string.online_catalog_room_language,
        stringResource(languageLabels[roomLanguage] ?: R.string.online_catalog_lang_any)))
      if (voiceAvailable) TextButton(enabled = enabled, onClick = onExpectVoice) {
        val label = if (expectVoice) R.string.online_catalog_voice_expected else R.string.online_catalog_voice_optional
        Text(stringResource(R.string.online_catalog_setting, stringResource(R.string.online_catalog_voice_filter),
          stringResource(label)))
      }
      TextButton(enabled = enabled, onClick = onWait) { Text(stringResource(R.string.online_catalog_wait)) }
    }
    page.rooms.forEach { room ->
      HorizontalDivider(Modifier.padding(vertical = 6.dp))
      Column(Modifier.fillMaxWidth()) {
        Text(room.name, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.online_catalog_summary, room.owner, room.capacity - room.players, room.capacity))
        Text(stringResource(R.string.online_catalog_room_language,
          stringResource(languageLabels[room.language] ?: R.string.online_catalog_lang_any)))
        Text(stringResource(voiceLabels[room.voice] ?: R.string.online_catalog_voice_unavailable))
        TextButton(enabled = enabled, onClick = { onJoin(room) }) { Text(stringResource(R.string.online_room_join)) }
      }
    }
    if (page.rooms.isNotEmpty()) Text(stringResource(R.string.online_catalog_latency_pending),
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (page.more) Text(stringResource(R.string.online_catalog_more))
  }
  TextButton(enabled = enabled, onClick = onRefresh) { Text(stringResource(R.string.online_catalog_refresh)) }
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
