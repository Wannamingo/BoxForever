package com.rfandango.haku_x.ui.settings

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.rfandango.haku_x.ui.theme.LocalAppFullscreen
import com.rfandango.haku_x.ui.common.onShoulderPress

enum class SettingsCategory(val label: Int) {
  GRAPHICS(R.string.interface_graphics), DISPLAY(R.string.interface_display),
  CONTROLS(R.string.ui_category_controls), AUDIO(R.string.exp_audio),
  TRANSLATION(R.string.tr_panel), GAMES(R.string.interface_library), SAVES(R.string.interface_saves),
  SYSTEM(R.string.interface_system), APP(R.string.ui_category_app),
}

data class SettingsEntry(val title: Int, val category: SettingsCategory, val aliases: String = "",
                         val path: Int? = null)
private data class SettingsJump(val title: Int, val generation: Int)
private val LocalSettingsJump = staticCompositionLocalOf<SettingsJump?> { null }
private val LocalRememberSettingsRow = staticCompositionLocalOf<((Int) -> Unit)?> { null }


internal val SettingsCategory.shortLabel get() = when (this) {
  SettingsCategory.GRAPHICS -> R.string.center_graphics
  SettingsCategory.DISPLAY -> R.string.center_screen
  SettingsCategory.GAMES -> R.string.center_games
  SettingsCategory.SYSTEM -> R.string.center_system
  SettingsCategory.SAVES -> R.string.center_saves
  else -> label
}

private val SettingsCategory.mark get() = when (this) {
  SettingsCategory.GRAPHICS -> Mark.CHIP
  SettingsCategory.DISPLAY -> Mark.DISPLAY
  SettingsCategory.CONTROLS -> Mark.PAD
  SettingsCategory.AUDIO -> Mark.AUDIO
  SettingsCategory.TRANSLATION -> Mark.TRANSLATION
  SettingsCategory.GAMES -> Mark.GRID
  SettingsCategory.SAVES -> Mark.DISK
  SettingsCategory.SYSTEM -> Mark.SLIDERS
  SettingsCategory.APP -> Mark.LAYERS
}

@Composable
internal fun SettingsLayout(
  title: String,
  onBack: () -> Unit,
  entries: List<SettingsEntry>,
  categories: List<SettingsCategory> = SettingsCategory.entries,
  subtitle: String? = null,
  snackbar: SnackbarHostState? = null,
  scopeLabel: String = stringResource(R.string.center_all),
  otherScopeLabel: String? = null,
  onOtherScope: (() -> Unit)? = null,
  actions: @Composable ColumnScope.() -> Unit = {},
  showBasics: Boolean = false,
  onShowBasics: (Boolean) -> Unit,
  basics: @Composable ColumnScope.(openTranslation: () -> Unit) -> Unit,
  initialCategory: SettingsCategory = categories.first(),
  gameKey: String? = null,
  overrides: Set<Int> = emptySet(),
  searchValue: @Composable (Int) -> String? = { null },
  content: @Composable ColumnScope.(SettingsCategory, Panel) -> Unit,
) {
  var selected by rememberSaveable { mutableStateOf(initialCategory.name) }
  val category = categories.firstOrNull { it.name == selected } ?: categories.first()
  var panel by rememberSaveable { mutableStateOf(category.startPanel) }
  // The shortcut in normal mode must not change the stored settings mode.
  var fromBasics by rememberSaveable { mutableStateOf(false) }
  val inBasics = showBasics && !fromBasics
  val basicsScroll = rememberScrollState()
  var searching by rememberSaveable { mutableStateOf(false) }
  var query by rememberSaveable { mutableStateOf("") }
  var generation by remember { mutableIntStateOf(0) }
  var jump by remember { mutableStateOf<SettingsJump?>(null) }
  var rememberedRow by rememberSaveable { mutableIntStateOf(0) }
  var returnTo by remember { mutableStateOf<Panel?>(null) }
  var menu by remember { mutableStateOf(false) }
  val searchFocus = remember { FocusRequester() }
  val menuFocus = remember { FocusRequester() }
  val detailFocus = remember { FocusRequester() }
  val tabFocus = remember(categories) { categories.associateWith { FocusRequester() } }
  val tileFocus = remember { Panel.entries.associateWith { FocusRequester() } }
  val input = LocalInputModeManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  val colors = MaterialTheme.colorScheme
  val scrollStates = categories.map { tab -> key(tab.name) { tab to rememberScrollState() } }.toMap()
  var shoulderTab by remember { mutableStateOf<SettingsCategory?>(null) }
  val menuTick = com.rfandango.haku_x.LocalMenuTick.current
  fun closeSearch() { searching = false; keyboard?.hide(); focus.clearFocus() }
  fun select(next: SettingsCategory, to: Panel = next.startPanel) {
    if (next != category || to != panel) menuTick()
    fromBasics = showBasics && gameKey == null && next == SettingsCategory.TRANSLATION
    if (showBasics && !fromBasics) onShowBasics(false)
    if (searching) closeSearch()
    menu = false
    selected = next.name
    panel = to
    rememberedRow = 0
    returnTo = null
    jump = null
  }
  fun step(direction: Int) {
    val index = if (inBasics) {
      if (direction > 0) 0 else categories.lastIndex
    } else (categories.indexOf(category) + direction).coerceIn(categories.indices)
    select(categories[index])
    shoulderTab = categories[index]
  }
  fun back() {
    when {
      searching -> closeSearch()
      fromBasics -> fromBasics = false
      showBasics -> if(gameKey==null) onBack() else onShowBasics(false)
      panel != category.startPanel -> {
        val old = panel
        select(category)
        returnTo = old
      }
      else -> onBack()
    }
  }
  fun toggleSearch() { if (searching) closeSearch() else searching = true }
  BackHandler(enabled = searching || showBasics || panel != category.startPanel) { back() }
  LaunchedEffect(searching) { if (searching) searchFocus.requestFocus() }
  val fullscreen = LocalAppFullscreen.current
  val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
  val context = LocalContext.current
  val indexed = remember(entries) { entries.distinctBy { it.title } }
  val dependencies = remember(searching, gameKey) {
    if (searching) com.rfandango.haku_x.data.ExperienceStore(context).effective(gameKey) else null
  }
  val matches = if (!searching) emptyList() else indexed.mapNotNull { entry ->
    val label = context.getString(entry.title)
    val path = listOfNotNull(context.getString(entry.category.shortLabel),
      entry.panel().takeUnless { it == entry.category.startPanel }?.let { context.getString(it.label) },
      entry.path?.let { context.getString(it) }).distinct().joinToString(" › ")
    if (query.isBlank() || SettingsSearch.matches(query, "$label $path " + context.getString(entry.category.label), entry.aliases))
      Triple(entry,label,path) else null
  }
  Scaffold(
    contentWindowInsets = if (fullscreen) WindowInsets.displayCutout else ScaffoldDefaults.contentWindowInsets,
    snackbarHost = { snackbar?.let { SnackbarHost(it) } },
    modifier = Modifier.onShoulderPress { step(it) }.onPreviewKeyEvent { e ->
      val event = e.nativeKeyEvent
      if (event.keyCode != KeyEvent.KEYCODE_BUTTON_B && event.keyCode != KeyEvent.KEYCODE_BUTTON_Y) false
      else {
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
          if (event.keyCode == KeyEvent.KEYCODE_BUTTON_B) back() else toggleSearch()
        }
        true
      }
    },
  ) { padding ->
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).imePadding()) {
      val availableWidth = maxWidth
      val wide = maxWidth >= 566.dp * font && maxWidth > maxHeight * 1.07f
      val short = maxHeight < 405.dp * font
      val denseHome = maxHeight < 540.dp * font && panel == Panel.HOME
      val keyboardMode = input.inputMode == InputMode.Keyboard
      LaunchedEffect(wide, category, panel, inBasics, searching, shoulderTab, returnTo) {
        if (searching || inBasics) return@LaunchedEffect
        val tab = shoulderTab
        val tile = returnTo
        if (keyboardMode || tab != null) {
          withFrameNanos { }
          when {
            tab != null -> (if (wide) tabFocus.getValue(tab) else menuFocus).requestFocus()
            tile != null -> tileFocus.getValue(tile).requestFocus()
            panel != category.startPanel && jump == null && rememberedRow == 0 -> detailFocus.requestFocus()
          }
        }
        shoulderTab = null
        returnTo = null
      }
      Column(Modifier.fillMaxSize()) {
        if (searching) {
          Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, singleLine = true,
              label = { Text(stringResource(R.string.ui_search_settings)) },
              keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
              keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); focus.clearFocus() }),
              modifier = Modifier.weight(1f).focusRequester(searchFocus))
            IconButton(onClick = ::closeSearch) { Icon(Icons.Default.Close, stringResource(R.string.ui_search_close)) }
          }
          LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (matches.isEmpty()) item { Text(stringResource(R.string.ui_search_empty), Modifier.padding(16.dp)) }
            items(matches, key = { it.first.title }) { (entry,label,path) ->
              val open = {
                // Navigate to the switch that reveals a hidden field. A search must never enable it.
                val destination = entry.searchDestination(dependencies)
                select(entry.category,destination.panel())
                rememberedRow = destination.title
                jump = SettingsJump(destination.title, ++generation)
              }
              ListItem(headlineContent = { Text(label) }, supportingContent = {
                val value = searchValue(entry.title)
                Text(if (value.isNullOrBlank()) path else "$path\n$value")
              }, modifier = Modifier.clip(RoundedCornerShape(12.dp)).centerAction(open))
            }
          }
          return@Column
        }
        Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(end = 4.dp),
          verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
          Column(Modifier.weight(1f)) {
            Text(subtitle?.takeIf { it.isNotBlank() } ?: title,
              style = if (wide) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleSmall,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (gameKey != null || wide) Text(scopeLabel, color = colors.primary,
              style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          if (otherScopeLabel != null && onOtherScope != null) {
            if (wide) TextButton(onClick = onOtherScope) { Text(otherScopeLabel) }
            else IconButton(onClick = onOtherScope) {
              CenterMark(if (gameKey == null) Mark.PAD else Mark.GRID, colors.primary,
                Modifier.size(20.dp).semantics { contentDescription = otherScopeLabel })
            }
          }
          val shortcut = stringResource(if(gameKey!=null) { if(inBasics) R.string.ux_all_settings else R.string.center_changed }
            else if(inBasics) R.string.advanced327 else R.string.normal327)
          if (wide || availableWidth >= 338.dp * font)
            TextButton(onClick = { if (fromBasics) back() else onShowBasics(!inBasics) }) { Text(shortcut) }
          else IconButton(onClick = { if (fromBasics) back() else onShowBasics(!inBasics) }) {
            CenterMark(Mark.SLIDERS, colors.primary, Modifier.size(20.dp).semantics { contentDescription = shortcut })
          }
          IconButton(onClick = ::toggleSearch) { Icon(Icons.Default.Search, stringResource(R.string.ui_search_settings)) }
        }
        HorizontalDivider(color = colors.outlineVariant)
        if (inBasics) {
          Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(basicsScroll).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            basics { select(SettingsCategory.TRANSLATION) }
          }
          return@Column
        }
        if (!wide) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = { step(-1) }, enabled = category != categories.first()) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(categories[(categories.indexOf(category)-1).coerceAtLeast(0)].shortLabel))
          }
          Box(Modifier.weight(1f)) {
            TextButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth().focusRequester(menuFocus)) {
              CenterMark(category.mark, colors.primary, Modifier.size(17.dp))
              Spacer(Modifier.width(7.dp))
              Text(stringResource(category.shortLabel))
              Icon(Icons.Default.ArrowDropDown, stringResource(R.string.center_sections))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
              for (tab in categories) DropdownMenuItem(text = { Text(stringResource(tab.shortLabel)) },
                leadingIcon = { CenterMark(tab.mark, colors.onSurface, Modifier.size(18.dp)) },
                onClick = { select(tab); shoulderTab = tab })
            }
          }
          IconButton(onClick = { step(1) }, enabled = category != categories.last()) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(categories[(categories.indexOf(category)+1).coerceAtMost(categories.lastIndex)].shortLabel))
          }
        }
        Row(Modifier.fillMaxWidth().weight(1f)) {
          if (wide) {
            Column(Modifier.width((availableWidth*.24f).coerceIn(145.dp * font, 210.dp * font)).fillMaxHeight()
              .background(colors.surfaceContainerLow).verticalScroll(rememberScrollState()).padding(8.dp),
              verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 5.dp)) {
              for (tab in categories) {
                val active = tab == category
                val ink = if (active) colors.primary else colors.onSurfaceVariant
                Row(Modifier.fillMaxWidth().heightIn(min = if (short) 40.dp else 46.dp)
                  .focusRequester(tabFocus.getValue(tab)).centerFocus(active).centerAction { select(tab) }
                  .padding(horizontal = 10.dp, vertical = 7.dp),
                  verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                  CenterMark(tab.mark, ink, Modifier.size(18.dp))
                  Text(stringResource(tab.shortLabel),color=ink,style=MaterialTheme.typography.labelLarge)
                }
              }
            }
            VerticalDivider(color = colors.outlineVariant)
          }
          key(category, panel) {
            val scroll = if (panel == Panel.HOME) scrollStates.getValue(category) else rememberScrollState()
            val restoredRow = remember { rememberedRow }
            val target = jump ?: restoredRow.takeIf { keyboardMode && it != 0 }?.let { SettingsJump(it,0) }
            val progress = remember { Animatable(0f) }
            LaunchedEffect(Unit) { progress.animateTo(1f,tween(if (panel == Panel.HOME) 180 else 160)) }
            CompositionLocalProvider(LocalSettingsJump provides target,
              LocalRememberSettingsRow provides { row ->
                rememberedRow = row
                if (jump != null && jump?.title != row) jump = null
              }) {
              Column(Modifier.weight(1f).fillMaxHeight().clipToBounds().graphicsLayer {
                translationX = (1f - progress.value) * 9.dp.toPx()
                alpha = .6f + .4f * progress.value
              }.verticalScroll(scroll).padding(horizontal = if (short) 10.dp else 14.dp, vertical = if (short || denseHome) 5.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (short || denseHome) 5.dp else 10.dp)) {
                if (panel == Panel.TRANSLATION) {
                  if (wide) Text(stringResource(category.label), style = MaterialTheme.typography.titleLarge)
                  content(category, panel)
                } else if (panel == Panel.HOME) {
                  SettingsHome(category, indexed, gameKey, overrides, searchValue, tileFocus, wide, denseHome,
                    open = { select(category,it) }, profiles = { content(category,Panel.HOME) })
                  actions()
                } else {
                  Row(Modifier.fillMaxWidth().heightIn(min=42.dp).focusRequester(detailFocus)
                    .centerFocus().centerAction { back() }.padding(6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.common_back), tint=colors.primary)
                    Text(stringResource(panel.label),style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                  }
                  if (panel == Panel.RESOLUTION || panel == Panel.FPS || panel == Panel.SHADERS) {
                    Text(stringResource(R.string.settings_applies_next_start), color = colors.onSurfaceVariant,
                      style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 10.dp))
                  }
                  content(category,panel)
                }
                Spacer(Modifier.height(6.dp))
              }
            }
          }
        }
        if (wide && !short && keyboardMode) {
          HorizontalDivider(color=colors.outlineVariant)
          Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=6.dp),horizontalArrangement=Arrangement.SpaceBetween){
            for ((code,label) in listOf("LB / RB" to R.string.center_tabs,"Y" to R.string.ui_search_settings,
              "A" to R.string.center_select,"B" to R.string.common_back)) {
              Text("$code  "+stringResource(label),style=MaterialTheme.typography.labelSmall,
                color=if (code=="A") colors.primary else colors.onSurfaceVariant)
            }
          }
        }
      }
    }
  }
}

@Composable
fun SettingsGroup(shown: Boolean, content: @Composable ColumnScope.() -> Unit) {
  if (!shown) return
  val colors = MaterialTheme.colorScheme
  Surface(shape = RoundedCornerShape(14.dp), color = colors.surfaceContainer,
    border = BorderStroke(1.dp, colors.outlineVariant), modifier = Modifier.fillMaxWidth()) {
    MaterialTheme(colorScheme = colors.copy(surface = colors.surfaceContainer)) {
      Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), content = content)
    }
  }
}

// Search can be selected by touch, then activated with the gamepad's A button.
internal fun Modifier.settingsActionFocus(focus: FocusRequester, activate: () -> Unit): Modifier =
  focusProperties { canFocus = true }.focusRequester(focus).onPreviewKeyEvent { event ->
    val key = event.nativeKeyEvent
    if (key.keyCode != KeyEvent.KEYCODE_BUTTON_A) false else {
      if (key.action == KeyEvent.ACTION_UP && !key.isCanceled) activate()
      true
    }
  }

@Composable
fun SettingsTarget(title: Int, focusTarget: FocusRequester? = null, content: @Composable () -> Unit) {
  val jump = LocalSettingsJump.current
  val selected = jump?.title == title
  val requester = remember { BringIntoViewRequester() }
  val rowFocus = focusTarget ?: remember { FocusRequester() }
  val rememberRow = LocalRememberSettingsRow.current
  val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
  LaunchedEffect(selected, jump?.generation, keyboardOpen) {
    if (selected && !keyboardOpen) {
      withFrameNanos { }
      val focused = runCatching { rowFocus.requestFocus() }.getOrDefault(false)
      requester.bringIntoView()
      if (!focused) runCatching { rowFocus.requestFocus() }
    }
  }
  val shape = RoundedCornerShape(16.dp)
  Box(Modifier.fillMaxWidth().bringIntoViewRequester(requester)
    .then(if (focusTarget == null) Modifier.focusRequester(rowFocus) else Modifier)
    .onFocusChanged { if (it.hasFocus) rememberRow?.invoke(title) }.clip(shape)
    .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
      .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = .3f)) else Modifier)) { content() }
}
