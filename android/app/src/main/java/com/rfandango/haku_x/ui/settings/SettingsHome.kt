package com.rfandango.haku_x.ui.settings

import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.*

internal fun Modifier.centerAction(action: () -> Unit): Modifier = composed {
  var down by remember { mutableStateOf<Long?>(null) }
  val tick = com.rfandango.haku_x.LocalMenuTick.current
  val activate = {
    tick()
    action()
  }
  onFocusChanged { if (!it.hasFocus) down = null }.onPreviewKeyEvent { e ->
    val event = e.nativeKeyEvent
    if (event.keyCode != KeyEvent.KEYCODE_BUTTON_A) false else {
      if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) down = event.downTime
      if (event.action == KeyEvent.ACTION_UP) {
        val accept = down == event.downTime && !event.isCanceled
        down = null
        if (accept) activate()
      }
      true
    }
  }.clickable(role=Role.Button, onClick=activate)
}

@Composable
internal fun Modifier.centerFocus(active: Boolean = false, tile: Boolean = false): Modifier {
  val colors = MaterialTheme.colorScheme
  var focused by remember { mutableStateOf(false) }
  val border by animateColorAsState(if (focused) colors.primary else Color.Transparent,tween(120),label="Settings focus")
  val fill by animateColorAsState(when {
    active || focused -> colors.primaryContainer
    tile -> colors.surfaceContainer
    else -> Color.Transparent
  },tween(120),label="Settings surface")
  val shape = RoundedCornerShape(if (tile) 13.dp else 9.dp)
  return onFocusChanged { focused = it.isFocused }.clip(shape).background(fill).border(2.dp,border,shape)
}

@Composable
internal fun ColumnScope.SettingsHome(
  category: SettingsCategory, entries: List<SettingsEntry>, gameKey: String?, overrides: Set<Int>,
  value: @Composable (Int) -> String?, focus: Map<Panel,FocusRequester>, wide: Boolean, short: Boolean,
  open: (Panel) -> Unit, profiles: @Composable ColumnScope.() -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val context = LocalContext.current
  val store = remember { ExperienceStore(context) }
  var revision by remember { mutableIntStateOf(0) }
  val effective = remember(gameKey,revision) { store.effective(gameKey) }
  val own = remember(gameKey,revision) { if (gameKey == null) emptySet() else store.own(gameKey).keys.map(::experienceLabel).toSet() }
  val auto = effective[ExperienceSetting.AUTO_PERFORMANCE] != 0
  val graphics = category == SettingsCategory.GRAPHICS
  val groups = remember(entries,category) { entries.filter { it.category == category }.groupBy { it.panel() } }
  if (graphics) {
    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
      Text(stringResource(R.string.extra_profile), Modifier.weight(1f), style=MaterialTheme.typography.titleMedium)
      val update = {
        runCatching { store.set(ExperienceSetting.AUTO_PERFORMANCE, if (auto) 0 else 1, gameKey) }
          .onSuccess { revision++ }.onFailure {
            android.widget.Toast.makeText(context,R.string.extra_save_failed,android.widget.Toast.LENGTH_LONG).show()
          }
        Unit
      }
      Row(Modifier.heightIn(min=44.dp).centerFocus().centerAction(update).padding(horizontal=5.dp),
        verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.center_auto),style=MaterialTheme.typography.labelLarge)
        Switch(checked=auto,onCheckedChange=null)
      }
    }
    if (auto) {
      Text(stringResource(R.string.center_auto_note),style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
    } else profiles()
  }
  if (wide || graphics) Text(stringResource(if (!graphics) category.shortLabel
    else if (auto) R.string.center_manual else R.string.center_details),
    style=if (graphics) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleLarge,
    color=if (graphics) colors.onSurfaceVariant else colors.onSurface)
  val panels = Panel.entries.filter { it != Panel.HOME && it in groups }
  val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = if (maxWidth < 310.dp * scale) 1 else 2
    val icons = maxWidth / columns >= 215.dp * scale
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
      for (pair in panels.chunked(columns)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
          for (p in pair) key(p) {
            val items = groups.getValue(p)
            val personal = gameKey != null && items.any { it.title in overrides || it.title in own }
            val label = stringResource(p.label)
            val summary = when (p) {
              Panel.RESOLUTION -> listOfNotNull(value(R.string.settings_scale),value(R.string.settings_upscale)).joinToString(" · ")
              Panel.FPS -> value(R.string.settings_fps_limit)
              Panel.SHADERS -> value(R.string.settings_async_shaders)
              Panel.DRIVER -> value(R.string.settings_gpu_driver_title)
              Panel.DYNAMIC -> if (effective[ExperienceSetting.DYNAMIC]==0) stringResource(R.string.center_off)
                else "${effective[ExperienceSetting.DYNAMIC_TARGET]} FPS"
              Panel.AUTO -> stringResource(R.string.center_tune)
              Panel.RATIO -> value(R.string.settings_aspect)
              Panel.FOLDERS -> value(R.string.settings_games_folder_add)
              Panel.VOLUME -> "${effective[ExperienceSetting.VOLUME]}%"
              Panel.COLOR -> stringResource(R.string.extra_brightness)+" · "+stringResource(R.string.extra_contrast)
              Panel.POST -> stringResource(PostShaders.label(effective[ExperienceSetting.POST_SHADER]))
              Panel.PROFILES -> stringResource(R.string.exp_profiles_desc).substringBefore(".")
              Panel.MENU_BUTTON -> stringResource(menuModes[effective[ExperienceSetting.MENU_MODE]])
              Panel.ABOUT -> stringResource(R.string.settings_support_title)
              else -> value(items.first().title) ?: items.map { stringResource(it.title) }
                .filterNot { it == label }.take(2).joinToString(" · ")
            }
            Row(Modifier.weight(1f).fillMaxHeight().heightIn(min = if (short) 60.dp else 73.dp)
              .focusRequester(focus.getValue(p)).centerFocus(tile=true).centerAction { open(p) }
              .padding(horizontal=if(icons)12.dp else 10.dp,vertical=if (short) 6.dp else 9.dp),
              verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
              if (icons) CenterMark(p.artwork, colors.onSurfaceVariant,Modifier.background(colors.surfaceContainerHighest,
                RoundedCornerShape(10.dp)).padding(8.dp).size(18.dp))
              Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(if (short) 1.dp else 3.dp)) {
                Text(label,style=MaterialTheme.typography.titleSmall)
                val impact=when(p) {
                  Panel.DYNAMIC,Panel.AUTO -> R.string.experimental327
                  Panel.DRIVER,Panel.COMPAT,Panel.CONSOLE,Panel.VIDEO -> R.string.risk327
                  Panel.RESOLUTION,Panel.FPS,Panel.SHADERS -> R.string.restart327
                  Panel.HUD,Panel.VOLUME,Panel.COLOR -> R.string.live327
                  else -> null
                }
                if(impact!=null) Text(stringResource(impact),style=MaterialTheme.typography.labelSmall,color=colors.primary)
                if (personal && !short) Text(stringResource(R.string.center_saved_for),style=MaterialTheme.typography.labelSmall,color=colors.primary)
                if (!summary.isNullOrBlank()) Text(if (personal && short) stringResource(R.string.center_saved_for)+" · "+summary else summary,style=MaterialTheme.typography.bodySmall,
                  color=if (personal) colors.primary else colors.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
              }
              if (icons) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,null,Modifier.size(16.dp),tint=colors.onSurfaceVariant)
            }
          }
          if (pair.size < columns) Spacer(Modifier.weight(1f))
        }
      }
    }
  }
}
