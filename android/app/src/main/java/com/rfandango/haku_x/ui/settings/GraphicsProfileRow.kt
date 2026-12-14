package com.rfandango.haku_x.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.GraphicsOptions
import com.rfandango.haku_x.data.GraphicsProfile
import com.rfandango.haku_x.ui.common.ChoiceDialog

@Composable
internal fun GraphicsProfileRow(options: GraphicsOptions, compact: Boolean = false, onApply: (GraphicsProfile) -> Unit) {
  var choosing by remember { mutableStateOf(false) }
  val current = GraphicsProfile.matching(options)
  val colors = MaterialTheme.colorScheme
  SettingsTarget(R.string.extra_profile) {
    if (compact) ListItem(headlineContent = { Text(stringResource(R.string.extra_profile)) },
      supportingContent = { Text(stringResource(profileLabel(current))) },
      modifier = Modifier.clickable { choosing = true })
    else Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
      BoxWithConstraints(Modifier.fillMaxWidth()) {
        val horizontal = maxWidth >= 294.dp * LocalDensity.current.fontScale
        val cards = listOf(GraphicsProfile.PERFORMANCE, GraphicsProfile.BALANCED, GraphicsProfile.QUALITY)
        if (horizontal) {
          val h = (maxWidth * .217f).coerceIn(90.dp,130.dp)
          Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in cards) ProfileTile(p, p == current, onApply, Modifier.weight(1f).fillMaxHeight().heightIn(min = h))
          }
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          for (p in cards) ProfileTile(p, p == current, onApply, Modifier.fillMaxWidth().heightIn(min = 70.dp))
        }
      }
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(if (current == null) R.string.extra_profile_custom else R.string.center_applies),
          Modifier.weight(1f), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        val economy = GraphicsProfile.ECONOMY
        val active = current == economy
        TextButton(onClick = { onApply(economy) }, modifier = Modifier.semantics { selected = active }) {
          if (active) Icon(Icons.Default.Check, null, Modifier.size(16.dp))
          Text(stringResource(R.string.center_power) + " · 30 FPS", style = MaterialTheme.typography.labelMedium)
        }
      }
    }
  }
  if (choosing) ChoiceDialog<GraphicsProfile?>(
    title = stringResource(R.string.extra_profile),
    options = GraphicsProfile.entries.map { it to (stringResource(profileLabel(it)) + "\n" + stringResource(profileDescription(it))) },
    current = current,
    onPick = { profile -> if (profile != null) onApply(profile); choosing = false },
    onDismiss = { choosing = false },
  )
}

@Composable
private fun ProfileTile(profile: GraphicsProfile, active: Boolean, apply: (GraphicsProfile) -> Unit, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  val shape = RoundedCornerShape(12.dp)
  val name = stringResource(if (profile == GraphicsProfile.PERFORMANCE) R.string.center_speed else profileLabel(profile))
  val description = stringResource(profileDescription(profile))
  var focused by remember { mutableStateOf(false) }
  Box(modifier.clip(shape).onFocusChanged { focused = it.isFocused }
    .border(if (focused) 3.dp else 2.dp, when {
      focused -> Color.White
      active -> colors.primary
      else -> Color.Transparent
    }, shape)
    .semantics { selected = active; stateDescription = description }
    .centerAction { apply(profile) }) {
    ProfileArt(profile, Modifier.matchParentSize())
    if (active) Icon(Icons.Default.Check, null, Modifier.align(Alignment.TopEnd).padding(7.dp)
      .background(colors.primary, CircleShape).padding(3.dp).size(14.dp), tint = colors.onPrimary)
    Column(Modifier.align(Alignment.BottomStart).padding(start = 9.dp, end = 5.dp, top = 25.dp, bottom = 8.dp)) {
      Text(name, color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
      Text("${profile.options.scale.toInt()}× · ${profile.options.fpsLimit} FPS", style = MaterialTheme.typography.labelMedium,
        color = Color(0xffe3edf2))
    }
  }
}

private fun profileLabel(profile: GraphicsProfile?) = when (profile) {
  GraphicsProfile.ECONOMY -> R.string.exp_economy
  GraphicsProfile.PERFORMANCE -> R.string.extra_profile_performance
  GraphicsProfile.BALANCED -> R.string.extra_profile_balanced
  GraphicsProfile.QUALITY -> R.string.extra_profile_quality
  null -> R.string.extra_profile_custom
}

private fun profileDescription(profile: GraphicsProfile) = when (profile) {
  GraphicsProfile.ECONOMY -> R.string.exp_economy_desc
  GraphicsProfile.PERFORMANCE -> R.string.extra_profile_performance_desc
  GraphicsProfile.BALANCED -> R.string.extra_profile_balanced_desc
  GraphicsProfile.QUALITY -> R.string.extra_profile_quality_desc
}
