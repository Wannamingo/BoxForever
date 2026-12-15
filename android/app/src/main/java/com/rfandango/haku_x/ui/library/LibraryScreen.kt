package com.rfandango.haku_x.ui.library

import android.content.res.Configuration
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import android.view.KeyEvent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.sp
import com.rfandango.haku_x.data.GameSynopses
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfandango.haku_x.R
import com.rfandango.haku_x.ui.theme.LocalAppFullscreen
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryLaunchMode
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.data.LibraryOrganization
import com.rfandango.haku_x.data.LibraryPosition
import com.rfandango.haku_x.data.LibraryView
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.Updates
import com.rfandango.haku_x.data.XisoConverter
import com.rfandango.haku_x.input.InputCapture
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.ProgressBlock
import com.rfandango.haku_x.ui.common.fractionOf
import com.rfandango.haku_x.ui.common.rememberFocusOnShow
import com.rfandango.haku_x.ui.theme.AppTheme
import com.rfandango.haku_x.ui.update.UpdateDialog

private enum class LibraryFilter { ALL, RECENT, FAVORITES, COLLECTION, NETWORK }
private enum class LibraryAction { DASHBOARD, SEARCH, REFRESH, THEME, FILTER, OPTIONS, SETTINGS, UPDATE, ONLINE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
  onLaunch: (Game) -> Unit,
  onOpenSettings: () -> Unit,
  onOpenGame: (Game, DiscInfo?) -> Unit,
  /** Start the game right into a savestate: its store and slot. */
  onLoadState: (Game, SaveStateStore, Int) -> Unit,
  /** The dashboard started (installed on C:, Dashboard). */
  onDashboard: () -> Unit,
  initialReturnGame: String? = null,
  vm: LibraryViewModel = viewModel(),
  onOnline: (() -> Unit)? = null,
  activeRoomLabel: Int? = null,
) {
  val state by vm.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val presentation = remember { LibraryPresentation(context) }
  val inputScope = rememberCoroutineScope()
  val gamepad = remember(inputScope) { LibraryGamepad(inputScope) }
  val inputMode = LocalInputModeManager.current
  var libraryView by remember { mutableStateOf(presentation.view) }
  val drumIndex = remember { mutableIntStateOf(0) }
  val covers = libraryView.isCoverGrid
  val carousel = libraryView == LibraryView.BOXES || libraryView == LibraryView.PERSPECTIVE
  var coverSize by remember { mutableIntStateOf(presentation.coverSize) }
  var carouselCoverSize by remember { mutableIntStateOf(presentation.carouselCoverSize) }
  var preferCompactBar by remember { mutableStateOf(presentation.compactLibraryBar) }
  val initialPosition = remember(initialReturnGame) { initialReturnGame?.let(presentation::returnPosition) }
  val initialFilter = LibraryFilter.entries.firstOrNull { it.name == initialPosition?.filter }
  var filter by rememberSaveable {
    mutableStateOf(initialFilter ?: when {
      initialReturnGame?.let { NetworkFolders.isNetwork(Uri.parse(it)) } == true -> LibraryFilter.NETWORK
      !state.hasLocalFolders && state.networkFolders.isNotEmpty() -> LibraryFilter.NETWORK
      else -> LibraryFilter.ALL
    })
  }
  var selectedCollection by rememberSaveable { mutableStateOf(initialPosition?.collection) }
  var returnTo by rememberSaveable { mutableStateOf(initialReturnGame) }
  var returningGame by remember { mutableStateOf(returnTo) }
  val returnPosition = remember { returningGame?.let(presentation::returnPosition) }
  val search = rememberTextFieldState(initialText = returnPosition?.query.orEmpty())
  val query = search.text.toString()
  fun clearReturn() {
    if (returnTo == returningGame) returnTo = null
    returningGame = null
  }
  var showCollections by rememberSaveable { mutableStateOf(false) }
  val organization by vm.organization.state.collectAsStateWithLifecycle()
  val collection = organization.collections.firstOrNull { it.id == selectedCollection }
  val activeFilter = if (filter == LibraryFilter.COLLECTION && collection == null) LibraryFilter.ALL else filter
  val recentOnly = activeFilter == LibraryFilter.RECENT
  val favoritesOnly = activeFilter == LibraryFilter.FAVORITES
  val network = when (activeFilter) {
    LibraryFilter.ALL -> false
    LibraryFilter.NETWORK -> true
    else -> null
  }
  val visibleGames = remember(state.games, state.info, query, state.unavailableGames, network) {
    state.visibleGames(query, network)
  }
  var recentUris by remember { mutableStateOf(presentation.recent) }
  val displayedGames = remember(recentOnly, favoritesOnly, collection, organization.favorites, recentUris, visibleGames, state.info) {
    if (recentOnly) {
      val byUri = visibleGames.associateBy { it.uri.toString() }
      recentUris.mapNotNull(byUri::get)
    } else {
      val members = if (favoritesOnly) organization.favorites else collection?.titles
      if (members == null) visibleGames else visibleGames.filter { LibraryOrganization.key(state.info[it.uri]) in members }
    }
  }
  val configuration = LocalConfiguration.current
  val shortWindow = configuration.screenHeightDp < 350 || configuration.screenWidthDp < 300
  val compactBar = preferCompactBar || shortWindow
  val shortLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
    configuration.screenWidthDp >= 480 &&
    (configuration.screenHeightDp < 420 || configuration.screenWidthDp >= configuration.screenHeightDp * 1.95f)
  val showHeaderIcon = !shortLandscape || configuration.screenWidthDp >= 600
  // The cached catalog can be published while a rescan is still running.
  val initialAnchor = returnPosition?.anchor?.takeIf { returningGame != null }
  val firstIndex = remember(initialAnchor, displayedGames) {
    if (initialAnchor == null) -1 else displayedGames.indexOfFirst { it.uri.toString() == initialAnchor }
  }
  val gridState = rememberLazyGridState(firstIndex.coerceAtLeast(0),
    if (firstIndex >= 0) returnPosition?.offset ?: 0 else 0)
  var anchorApplied by remember { mutableStateOf(firstIndex >= 0) }
  LaunchedEffect(firstIndex, returningGame) {
    if (!anchorApplied && firstIndex >= 0 && returningGame != null && libraryView.isCoverGrid) {
      anchorApplied = true
      gridState.requestScrollToItem(firstIndex, returnPosition?.offset ?: 0)
    }
  }
  val pullToRefresh = rememberPullToRefreshState()
  fun selectFilter(next: LibraryFilter, group: String? = null) {
    if (filter != next || selectedCollection != group) {
      gamepad.cancelLetterRepeat()
      clearReturn()
      gridState.requestScrollToItem(0)
    }
    filter = next
    selectedCollection = group
  }
  fun rememberPosition(game: Game) {
    val anchor = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == gridState.firstVisibleItemIndex }
    presentation.rememberPosition(LibraryPosition(game.uri.toString(), activeFilter.name, selectedCollection,
      query, anchor?.key as? String, gridState.firstVisibleItemScrollOffset,
      keyboard = inputMode.inputMode == InputMode.Keyboard))
  }
  if (showCollections) LibraryCollectionsDialog(vm.organization, onDismiss = { showCollections = false }, onPick = {
    selectFilter(LibraryFilter.COLLECTION, it)
    showCollections = false
  })
  var libraryMenu by remember { mutableStateOf(false) }
  var themeMenu by remember { mutableStateOf(false) }
  var filterMenu by remember { mutableStateOf(false) }
  var addNetwork by remember { mutableStateOf(false) }
  var manageNetwork by remember { mutableStateOf(false) }
  var coverRevision by remember { mutableIntStateOf(0) }
  var detailsRequest by remember { mutableStateOf<Game?>(null) }
  LaunchedEffect(detailsRequest) {
    val game = detailsRequest ?: return@LaunchedEffect
    val disc = vm.resolveDisc(game)
    detailsRequest = null
    returnTo = game.uri.toString()
    rememberPosition(game)
    onOpenGame(game, disc)
  }
  var showCoverSize by remember { mutableStateOf(false) }
  if (showCoverSize) com.rfandango.haku_x.ui.common.ChoiceDialog(
    title = stringResource(R.string.ui_library_cover_size),
    options = listOf(0 to stringResource(R.string.ui_library_cover_small),
      1 to stringResource(R.string.ui_library_cover_medium), 2 to stringResource(R.string.ui_library_cover_large)),
    current = if (carousel) carouselCoverSize else coverSize,
    onPick = {
      if (carousel) {
        carouselCoverSize = it
        presentation.carouselCoverSize = it
      } else {
        coverSize = it
        presentation.coverSize = it
      }
      showCoverSize = false
    },
    onDismiss = { showCoverSize = false },
  )

  val update by Updates.available.collectAsStateWithLifecycle()
  var updateDialog by remember { mutableStateOf(false) }
  var dashboardAsk by remember { mutableStateOf(false) }
  var restoreSettingsFocus by rememberSaveable { mutableStateOf(false) }
  val returningFromSettings = remember { restoreSettingsFocus }
  val settingsFocus = rememberLibraryReturnFocus(returningFromSettings)
  LaunchedEffect(returningFromSettings) { if (returningFromSettings) restoreSettingsFocus = false }
  val toolbarFocus = remember(settingsFocus) {
    LibraryAction.entries.associateWith { if (it == LibraryAction.SETTINGS) settingsFocus else FocusRequester() }
  }
  val controlsAvailable = LocalWindowInfo.current.isWindowFocused && WindowInsets.ime.getBottom(LocalDensity.current) == 0 &&
    !libraryMenu && !filterMenu && !themeMenu && !showCollections && !showCoverSize && !addNetwork && !manageNetwork &&
    !updateDialog && !dashboardAsk && state.conversion == null
  val filterPages = buildList {
    add(LibraryFilter.ALL to null)
    add(LibraryFilter.RECENT to null)
    add(LibraryFilter.FAVORITES to null)
    organization.collections.forEach { add(LibraryFilter.COLLECTION to it.id) }
    add(LibraryFilter.NETWORK to null)
  }
  fun changeFilterPage(step: Int) {
    val index = filterPages.indexOf(activeFilter to collection?.id).coerceAtLeast(0)
    val (next, group) = filterPages[(index + step).mod(filterPages.size)]
    // Keep a focused control when the previous page had games and the next page is empty.
    inputMode.requestInputMode(InputMode.Keyboard)
    toolbarFocus.getValue(LibraryAction.FILTER).requestFocus()
    selectFilter(next, group)
  }
  // Launcher dispatch works even before Compose focuses the first library control.
  val handleInput by rememberUpdatedState<(android.view.InputEvent) -> Boolean> { event ->
    val step = when ((event as? KeyEvent)?.keyCode) {
      KeyEvent.KEYCODE_BUTTON_L1 -> -1
      KeyEvent.KEYCODE_BUTTON_R1 -> 1
      else -> 0
    }
    if (controlsAvailable && step != 0 && event is KeyEvent) {
      if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) changeFilterPage(step)
      true
    } else gamepad.dispatch(event, controlsAvailable)
  }
  DisposableEffect(gamepad, context) {
    val handler: (android.view.InputEvent) -> Boolean = { handleInput(it) }
    val inputManager = context.getSystemService(InputManager::class.java)
    val listener = object : InputManager.InputDeviceListener {
      override fun onInputDeviceAdded(deviceId: Int) = gamepad.refreshControllers()
      override fun onInputDeviceChanged(deviceId: Int) = onInputDeviceRemoved(deviceId)
      override fun onInputDeviceRemoved(deviceId: Int) {
        gamepad.removeDevice(deviceId)
        gamepad.refreshControllers()
      }
    }
    InputCapture.listener = handler
    inputManager?.registerInputDeviceListener(listener, null)
    gamepad.refreshControllers()
    onDispose {
      if (InputCapture.listener === handler) InputCapture.listener = null
      inputManager?.unregisterInputDeviceListener(listener)
    }
  }
  fun toolbarTarget(action: LibraryAction, activate: (() -> Unit)? = null): Modifier =
    Modifier.focusRequester(toolbarFocus.getValue(action)).onPreviewKeyEvent { event ->
      if (event.key != Key.ButtonA || activate == null) false
      else {
        if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) activate()
        true
      }
    }
  val openDashboard = { if (state.dashboard) onDashboard() else dashboardAsk = true }
  val openSettings = { restoreSettingsFocus = true; onOpenSettings() }
  val pickDashboard = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri != null) vm.installDashboard(uri)
  }
  val pickDisc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
    if (uri != null) {
      com.rfandango.haku_x.data.Storage.persistPermission(context, uri, write = false)
      onLaunch(Game(uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString(), uri, "", 0, uri))
    }
  }
  LifecycleResumeEffect(Unit) {
    vm.onResume()
    recentUris = presentation.recent
    coverRevision++
    onPauseOrDispose { gamepad.reset() }
  }

  val contentInsets = if (LocalAppFullscreen.current) WindowInsets.displayCutout.union(WindowInsets.ime)
    else WindowInsets.safeDrawing.union(WindowInsets.tappableElement)
  val colors = MaterialTheme.colorScheme
  Scaffold(contentWindowInsets = contentInsets, containerColor = if (covers) colors.surfaceContainerLow else colors.background) { padding ->
    @Composable
    fun LibraryOptions(modifier: Modifier = Modifier) {
      Box {
        val open = { libraryMenu = true }
        IconButton(onClick = open, modifier = modifier.then(toolbarTarget(LibraryAction.OPTIONS, open))) {
          Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.ui_library_options))
        }
        DropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
          if (onOnline != null) DropdownMenuItem(text = { Text(stringResource(R.string.online_room_title)) },
            onClick = { libraryMenu = false; onOnline() })
          if (compactBar) DropdownMenuItem(
            text = { Text(stringResource(R.string.library_refresh)) },
            leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
            onClick = { libraryMenu = false; vm.refresh() },
          )
          DropdownMenuItem(text = { Text(stringResource(R.string.library_open_disc_image)) }, onClick = {
            libraryMenu = false
            pickDisc.launch(arrayOf("*/*"))
          })
          DropdownMenuItem(text = { Text(stringResource(R.string.network_folder_add)) }, onClick = {
            libraryMenu = false
            addNetwork = true
          })
          DropdownMenuItem(text = { Text(stringResource(R.string.network_folder_list)) }, onClick = {
            libraryMenu = false
            manageNetwork = true
          })
          if (covers || carousel) DropdownMenuItem(text = { Text(stringResource(R.string.ui_library_cover_size)) }, onClick = {
            libraryMenu = false
            showCoverSize = true
          })
          DropdownMenuItem(
            enabled = !shortWindow,
            text = { Text(stringResource(R.string.ui_library_compact_bar)) },
            leadingIcon = { Checkbox(checked = compactBar, onCheckedChange = null) },
            onClick = {
              libraryMenu = false
              preferCompactBar = !preferCompactBar
              presentation.compactLibraryBar = preferCompactBar
            },
          )
          if (compactBar && update != null) DropdownMenuItem(text = { Text(stringResource(R.string.update_available_icon)) },
            onClick = { libraryMenu = false; updateDialog = true })
          HorizontalDivider()
          for (view in LibraryView.entries) {
            DropdownMenuItem(
              text = { Text(stringResource(when (view) {
                LibraryView.LIST -> R.string.ui_library_list
                LibraryView.COVERS -> R.string.ui_library_covers
                LibraryView.SHOWCASE -> R.string.ui_library_showcase
                LibraryView.BOXES -> R.string.ui_library_boxes
                LibraryView.PERSPECTIVE -> R.string.ui_library_perspective
                LibraryView.ARC -> R.string.ui_library_arc
                LibraryView.REEL -> R.string.ui_library_reel
              })) },
              leadingIcon = { RadioButton(selected = libraryView == view, onClick = null) },
              onClick = {
                libraryMenu = false
                libraryView = view
                presentation.view = view
              },
            )
          }
        }
      }
    }

    @Composable
    fun LibraryHeader(modifier: Modifier) {
      Row(modifier.padding(horizontal = if (shortLandscape) 8.dp else 16.dp, vertical = if (shortLandscape) 2.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        // Compose painterResource accepts bitmap/vector resources, not adaptive launcher XML.
        if (showHeaderIcon) Image(painterResource(R.drawable.bf_library_icon), null,
          Modifier.size(if (shortLandscape) 34.dp else 44.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f).padding(start = if (showHeaderIcon) 12.dp else 0.dp)) {
          Text(stringResource(R.string.ui_library_title), style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(pluralStringResource(R.plurals.ui_library_count, displayedGames.size, displayedGames.size), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        LibraryOptions()
      }
    }

    @Composable
    fun CompactToolbar() {
      val theme by AppTheme.mode.collectAsStateWithLifecycle()
      val filters = listOf(
        LibraryFilter.ALL to stringResource(R.string.ui_library_filter_all),
        LibraryFilter.RECENT to stringResource(R.string.ui_library_filter_recent),
        LibraryFilter.FAVORITES to stringResource(R.string.library_favorites),
        LibraryFilter.NETWORK to stringResource(R.string.library_filter_network),
      )
      val filterName = collection?.name ?: filters.first { it.first == activeFilter }.second
      val filterLabel = stringResource(R.string.library_filter_current, filterName)
      val themes = AppTheme.choices
      BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        val drums = libraryView.isDrum
        val buttonWidth = if (drums) (maxWidth / 9).coerceIn(32.dp, 48.dp)
          else if (maxWidth >= 352.dp) 48.dp else ((maxWidth - 56.dp) / 6).coerceIn(32.dp, 42.dp)
        val tabs = maxWidth >= 590.dp && LocalDensity.current.fontScale <= 1.15f
        var searchOpen by remember { mutableStateOf(query.isNotEmpty()) }
        var focusSearch by remember { mutableStateOf(false) }
        val showDrum = drums && !searchOpen && query.isEmpty()
        val showTabs = !drums && tabs && !searchOpen && query.isEmpty() && activeFilter != LibraryFilter.COLLECTION &&
          activeFilter != LibraryFilter.NETWORK
        val withFilterLabel = if (showDrum) maxWidth >= 304.dp && LocalDensity.current.fontScale <= 1.4f
          else !drums && maxWidth >= 440.dp && !showTabs
        val withWordmark = !drums && LocalDensity.current.fontScale <= 1.15f && maxWidth >= (if (showTabs) 680.dp else 560.dp)
        val button = Modifier.width(buttonWidth)
        val filterWidth = (maxWidth * .25f).coerceAtMost(164.dp)
        @Composable
        fun FilterPicker() {
          Box {
            val open = { filterMenu = true }
            val filterSize = if (showDrum && withFilterLabel) Modifier.width(filterWidth)
              else if (withFilterLabel) Modifier.widthIn(min = buttonWidth, max = 132.dp) else button
            val target = filterSize.then(toolbarTarget(LibraryAction.FILTER, open))
            if (withFilterLabel) TextButton(onClick = open, modifier = target, contentPadding = PaddingValues(horizontal = 6.dp)) {
              if (!showDrum) {
                Icon(Icons.AutoMirrored.Filled.List, filterLabel, Modifier.size(20.dp))
                Spacer(Modifier.width(4.dp))
              }
              Text(filterName, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
              Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(16.dp))
            } else IconButton(onClick = open, modifier = target) {
              Icon(Icons.AutoMirrored.Filled.List, filterLabel)
            }
            DropdownMenu(filterMenu, onDismissRequest = { filterMenu = false }) {
              filters.forEach { (item, label) ->
                DropdownMenuItem(text = { Text(label) }, leadingIcon = { RadioButton(item == activeFilter, onClick = null) },
                  onClick = { selectFilter(item); filterMenu = false })
              }
              HorizontalDivider()
              DropdownMenuItem(text = { Text(stringResource(R.string.library_collections)) },
                onClick = { showCollections = true; filterMenu = false })
              organization.collections.forEach { group ->
                DropdownMenuItem(text = { Text(group.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  leadingIcon = { RadioButton(group.id == collection?.id, onClick = null) },
                  onClick = { selectFilter(LibraryFilter.COLLECTION, group.id); filterMenu = false })
              }
            }
          }
        }
        Row(Modifier.fillMaxWidth().height(if (showDrum) 48.dp else 52.dp), verticalAlignment = Alignment.CenterVertically) {
          IconButton(onClick = openDashboard, modifier = button.then(toolbarTarget(LibraryAction.DASHBOARD, openDashboard))) {
            Image(painterResource(R.drawable.bf_library_icon), stringResource(R.string.library_dashboard),
              Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
          }
          if (withWordmark) Text("BoxForever", Modifier.padding(end = 16.dp),
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
          if (showDrum) {
            FilterPicker()
            val count = displayedGames.size
            val position = (drumIndex.intValue + 1).coerceAtMost(count)
            Text("$position / $count", Modifier.weight(1f), textAlign = TextAlign.Center,
              color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
            val open = { focusSearch = true; searchOpen = true }
            IconButton(onClick = open, modifier = button.then(toolbarTarget(LibraryAction.SEARCH, open))) {
              Icon(Icons.Filled.Search, stringResource(R.string.library_search_hint))
            }
          } else if (showTabs) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
              for ((item, label) in filters.take(3)) {
                val selected = item == activeFilter
                val accent = MaterialTheme.colorScheme.primary
                TextButton(onClick = { selectFilter(item) }, contentPadding = PaddingValues(horizontal = 8.dp),
                  modifier = Modifier.drawWithContent {
                    drawContent()
                    if (selected) drawLine(accent, Offset(8.dp.toPx(), size.height - 2.dp.toPx()),
                      Offset(size.width - 8.dp.toPx(), size.height - 2.dp.toPx()), 2.dp.toPx())
                  }) {
                  Text(label, color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
              }
            }
            val open = { focusSearch = true; searchOpen = true }
            IconButton(onClick = open, modifier = button.then(toolbarTarget(LibraryAction.SEARCH, open))) {
              Icon(Icons.Filled.Search, stringResource(R.string.library_search_hint))
            }
          } else {
            BoxWithConstraints(Modifier.weight(1f)) {
              SearchField(search, Modifier.fillMaxWidth().then(toolbarTarget(LibraryAction.SEARCH)),
                compact = true, showHint = maxWidth >= 102.dp, openOnShow = (drums || tabs) && focusSearch)
            }
            if ((drums || tabs) && (searchOpen || query.isNotEmpty())) IconButton(onClick = {
              search.edit { replace(0, length, "") }
              focusSearch = false
              searchOpen = false
            }, modifier = button) {
              Icon(Icons.Filled.Close, stringResource(R.string.ui_search_close))
            }
          }
          Box {
            val open = { themeMenu = true }
            IconButton(onClick = open, modifier = button.then(toolbarTarget(LibraryAction.THEME, open))) {
              Icon(painterResource(R.drawable.ic_library_theme), stringResource(R.string.settings_theme))
            }
            DropdownMenu(themeMenu, onDismissRequest = { themeMenu = false }) {
              themes.forEach { (mode, label) ->
                DropdownMenuItem(text = { Text(stringResource(label)) },
                  leadingIcon = { RadioButton(mode == theme, onClick = null) },
                  onClick = { AppTheme.set(context, mode); themeMenu = false })
              }
            }
          }
          if (!showDrum) FilterPicker()
          LibraryOptions(button)
          IconButton(onClick = openSettings, modifier = button.then(toolbarTarget(LibraryAction.SETTINGS, openSettings))) {
            Icon(Icons.Filled.Settings, stringResource(R.string.settings_title))
          }
        }
      }
    }

    @Composable
    fun LibraryToolbar(modifier: Modifier) {
      Row(
        modifier.padding(start = 4.dp, end = 4.dp, top = if (shortLandscape || compactBar) 0.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // the dashboard (Xbox Live's accounts): started, or installed from its zip first
        IconButton(
          onClick = openDashboard,
          modifier = Modifier.padding(end = 4.dp).then(toolbarTarget(LibraryAction.DASHBOARD, openDashboard)),
        ) {
          Icon(Icons.Filled.Home, contentDescription = stringResource(R.string.library_dashboard))
        }
        SearchField(search, Modifier.weight(1f).then(toolbarTarget(LibraryAction.SEARCH)))
        // a newer release found by a check: its notes and download
        if (update != null) {
          val open = { updateDialog = true }
          IconButton(onClick = open, modifier = Modifier.padding(start = 4.dp).then(toolbarTarget(LibraryAction.UPDATE, open))) {
            Icon(
              painterResource(R.drawable.ic_update),
              contentDescription = stringResource(R.string.update_available_icon),
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        }
        // the folders listed again, as a pull does (a controller can't pull)
        IconButton(onClick = vm::refresh, modifier = Modifier.padding(start = 4.dp).then(toolbarTarget(LibraryAction.REFRESH, vm::refresh))) {
          Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.library_refresh))
        }
        IconButton(onClick = openSettings, modifier = toolbarTarget(LibraryAction.SETTINGS, openSettings)) {
          Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title))
        }
      }
    }

    Column(Modifier.padding(padding).fillMaxSize()) {
      if (compactBar) {
        CompactToolbar()
      } else if (shortLandscape) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          LibraryHeader(Modifier.weight(.33f))
          LibraryToolbar(Modifier.weight(.67f))
        }
      } else {
        LibraryHeader(Modifier.fillMaxWidth())
        LibraryToolbar(Modifier.fillMaxWidth())
      }
      if (!compactBar) Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
          .padding(start = 16.dp, end = 16.dp, top = if (shortLandscape) 0.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilterChip(modifier = Modifier.focusRequester(toolbarFocus.getValue(LibraryAction.FILTER)),
          selected = activeFilter == LibraryFilter.ALL, onClick = { selectFilter(LibraryFilter.ALL) },
          label = { Text(stringResource(R.string.ui_library_filter_all)) })
        FilterChip(selected = recentOnly, onClick = { selectFilter(LibraryFilter.RECENT) },
          label = { Text(stringResource(R.string.ui_library_filter_recent)) })
        FilterChip(selected = favoritesOnly, onClick = { selectFilter(LibraryFilter.FAVORITES) },
          label = { Text(stringResource(R.string.library_favorites)) })
        FilterChip(selected = collection != null, onClick = { showCollections = true }, label = {
          Text(collection?.name ?: stringResource(R.string.library_collections), maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp))
        })
        FilterChip(selected = activeFilter == LibraryFilter.NETWORK, onClick = { selectFilter(LibraryFilter.NETWORK) },
          label = { Text(stringResource(R.string.library_filter_network)) })
      }
      if (activeRoomLabel != null && onOnline != null) {
        FilterChip(selected = false, onClick = onOnline,
          modifier = Modifier.padding(horizontal = 16.dp).then(toolbarTarget(LibraryAction.ONLINE, onOnline)),
          label = { Text(stringResource(activeRoomLabel)) })
      }
      val scan = state
      // Never change a populated grid's constraints when scanning starts or finishes.
      if (scan.loading && displayedGames.isEmpty()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
          Text(if (scan.toRead > 0) stringResource(R.string.library_loading_discs, scan.read, scan.toRead)
            else stringResource(R.string.library_loading_games), style = MaterialTheme.typography.bodySmall)
          if (scan.toRead > 0) {
            // The progress lambda also runs outside composition, including as a new scan starts.
            val fraction = (scan.read.toFloat() / scan.toRead).coerceIn(0f, 1f)
            androidx.compose.material3.LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
          } else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
      }
      if (displayedGames.isNotEmpty()) Box(Modifier.fillMaxWidth().height(3.dp)) {
        if (scan.loading) {
          val label = if (scan.toRead > 0) stringResource(R.string.library_loading_discs, scan.read, scan.toRead)
            else stringResource(R.string.library_loading_games)
          val bar = Modifier.fillMaxSize().semantics { contentDescription = label }
          if (scan.toRead > 0) {
            val progress = (scan.read.toFloat() / scan.toRead).coerceIn(0f, 1f)
            androidx.compose.material3.LinearProgressIndicator(progress = { progress }, modifier = bar)
          } else androidx.compose.material3.LinearProgressIndicator(bar)
        }
      }
      val pullEnabled = inputMode.inputMode == InputMode.Touch
      Box(Modifier.weight(1f).fillMaxWidth().padding(top = if (shortLandscape) 0.dp else 4.dp)
        .drawWithContent {
          drawContent()
          if (pullEnabled && !scan.loading) {
            val fraction = pullToRefresh.distanceFraction.coerceIn(0f, 1f)
            if (fraction > 0f) {
              val stroke = 2.dp.toPx()
              drawLine(colors.primary, Offset(0f, stroke / 2f), Offset(size.width * fraction, stroke / 2f), stroke)
            }
          }
        }
        .pullToRefresh(state.loading, pullToRefresh, enabled = pullEnabled, onRefresh = vm::refresh)) {
        when {
          displayedGames.isNotEmpty() -> key(activeFilter, selectedCollection) { GameList(displayedGames, organization.favorites, state.info, state.icons, state.unavailableGames,
            { game -> rememberPosition(game); onLaunch(game) }, { game, disc ->
              if (disc == null && state.loading) detailsRequest = game else {
                detailsRequest = null
                returnTo = game.uri.toString()
                rememberPosition(game)
                onOpenGame(game, disc)
              }
            }, { game, store, slot -> rememberPosition(game); onLoadState(game, store, slot) },
            vm::resolveDisc, libraryView, coverSize, presentation, coverRevision,
            gridState, query, recentOnly, returningGame, carouselCoverSize, presentation.libraryHaptics,
            gamepad, controlsAvailable, returnPosition?.takeIf { it.game == returningGame },
            restoreReady = !state.loading && (returnPosition == null || returnPosition.query == query),
            onRestored = ::clearReturn,
            onDrumIndex = { drumIndex.intValue = it },
          ) }
          state.loading -> Unit
          activeFilter == LibraryFilter.NETWORK && state.networkFolders.isEmpty() ->
            Message(stringResource(R.string.network_folder_empty)) {
              TextButton(onClick = { addNetwork = true }) { Text(stringResource(R.string.network_folder_add)) }
            }
          activeFilter == LibraryFilter.NETWORK && state.networkFolders.all { it in state.unavailableFolders } ->
            Message(stringResource(R.string.network_folders_unavailable)) {
              TextButton(onClick = vm::refresh) { Text(stringResource(R.string.library_refresh)) }
            }
          activeFilter == LibraryFilter.ALL && !state.localFolderReady -> Message(stringResource(R.string.library_no_folder)) {
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.settings_games_folder_title)) }
          }
          recentOnly -> Message(stringResource(if (query.isBlank()) R.string.ui_library_recent_empty
            else R.string.ui_library_no_matches))
          (favoritesOnly || collection != null) && query.isBlank() -> Message(stringResource(R.string.library_group_empty))
          query.isNotBlank() -> Message(stringResource(R.string.ui_library_no_matches))
          activeFilter == LibraryFilter.NETWORK -> Message(stringResource(R.string.network_folder_no_games))
          else -> Message(stringResource(R.string.library_empty_games))
        }
      }
    }
  }

  state.conversion?.let { ConversionDialog(it, vm) }
  if (addNetwork) NetworkFolderDialog(onClose = { addNetwork = false }, onSaved = {
    addNetwork = false
    selectFilter(LibraryFilter.NETWORK)
    vm.refresh()
  })
  if (manageNetwork) NetworkFolderList(onClose = { manageNetwork = false }, onChanged = vm::refresh)
  if (updateDialog) {
    update?.let { UpdateDialog(it, onDismiss = { updateDialog = false }) }
  }
  if (dashboardAsk) {
    ConfirmDialog(
      title = stringResource(R.string.library_dashboard_install_title),
      text = stringResource(R.string.library_dashboard_install_text),
      confirm = stringResource(R.string.library_dashboard_choose),
      onConfirm = {
        dashboardAsk = false
        pickDashboard.launch(arrayOf("application/zip", "application/x-zip-compressed"))
      },
      onDismiss = { dashboardAsk = false },
    )
  }
  state.dashboardInstall?.let { DashboardInstallDialog(it, onStart = onDashboard, onDismiss = vm::dismissDashboardInstall) }
}

/** The dashboard's install from its zip: its progress, then installed (to start now) or why not. */
@Composable
private fun DashboardInstallDialog(j: DashboardInstall, onStart: () -> Unit, onDismiss: () -> Unit) {
  val context = LocalContext.current
  AlertDialog(
    onDismissRequest = { if (j.finished) onDismiss() },
    properties = DialogProperties(dismissOnBackPress = j.finished, dismissOnClickOutside = j.finished),
    title = {
      Text(stringResource(when {
        j.error != null -> R.string.hdd_dashboard_failed
        j.finished -> R.string.hdd_dashboard_done
        else -> R.string.hdd_dashboard_installing
      }))
    },
    text = {
      when {
        j.error != null -> Text(j.error)
        j.finished -> Text(stringResource(R.string.library_dashboard_installed))
        else -> ProgressBlock(
          fractionOf(j.done, j.total),
          j.what.ifEmpty { "${Formatter.formatShortFileSize(context, j.done)} / ${Formatter.formatShortFileSize(context, j.total)}" },
        )
      }
    },
    confirmButton = {
      if (j.finished && j.error == null) {
        TextButton(onClick = { onDismiss(); onStart() }) { Text(stringResource(R.string.library_dashboard_start)) }
      } else if (j.finished) {
        TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
      }
    },
    dismissButton = {
      if (j.finished && j.error == null) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.library_dashboard_later)) }
      }
    },
  )
}

/**
 * The games, as cards. A fast scroll brings several cards in a frame, and the
 * debug build's Compose code runs interpreted (a debuggable app is never
 * compiled ahead of time), so each card is kept cheap to compose: a bordered
 * box rather than an OutlinedCard's Surface, its icon a bitmap the view model
 * decoded, the ID and the region flags one text, painters and strings shared
 * by every card, and game details opened only on demand.
 * With a controller the focused card is outlined in green; A opens its launch choices,
 * Y or select (or holding A) opens its details screen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameList(
  games: List<Game>,
  favorites: Set<String>,
  info: Map<Uri, DiscInfo>,
  icons: Map<Uri, ImageBitmap>,
  unavailable: Set<Uri>,
  onLaunch: (Game) -> Unit,
  onOpenGame: (Game, DiscInfo?) -> Unit,
  onLoadState: (Game, SaveStateStore, Int) -> Unit,
  resolveDisc: suspend (Game) -> DiscInfo?,
  libraryView: LibraryView,
  coverSize: Int,
  presentation: LibraryPresentation,
  coverRevision: Int,
  gridState: LazyGridState,
  query: String,
  recentOnly: Boolean,
  returningGame: String?,
  carouselCoverSize: Int,
  libraryHaptics: Boolean,
  gamepad: LibraryGamepad,
  controlsAvailable: Boolean,
  returnPosition: LibraryPosition?,
  restoreReady: Boolean,
  onRestored: () -> Unit,
  onDrumIndex: (Int) -> Unit,
) {
  var launchFor by remember { mutableStateOf<Game?>(null) }
  var unavailableGame by remember { mutableStateOf<Game?>(null) }
  val highlightFocus = gamepad.connected && LocalInputModeManager.current.inputMode == InputMode.Keyboard
  val transition = LocalLibraryLaunchTransition.current
  fun launchGame(game: Game) {
    if (transition?.active != null || launchFor != null) return
    if (game.uri in unavailable) unavailableGame = game
    else if (presentation.launchMode == LibraryLaunchMode.START) onLaunch(game)
    else launchFor = game
  }
  val carousel = libraryView == LibraryView.BOXES || libraryView == LibraryView.PERSPECTIVE
  val navigationEnabled = controlsAvailable && launchFor == null && unavailableGame == null && transition?.active == null
  DisposableEffect(gamepad, navigationEnabled, carousel, recentOnly) {
    gamepad.enabled = navigationEnabled
    gamepad.horizontal = carousel
    onDispose {
      gamepad.enabled = false
      gamepad.reset()
    }
  }
  BoxWithConstraints(Modifier.fillMaxSize()) {
    if (carousel) {
      key(libraryView, recentOnly) {
        GameBoxCarousel(games, info, icons, unavailable, presentation, coverRevision, query, recentOnly,
          perspective = libraryView == LibraryView.PERSPECTIVE, launchGame = ::launchGame, openGame = onOpenGame,
          returningGame = returningGame, coverSize = carouselCoverSize, haptics = libraryHaptics,
          gamepad = gamepad, navigationEnabled = navigationEnabled, highlightFocus = highlightFocus)
      }
    } else if (libraryView.isDrum) {
      LibraryDetailsView(games, info, icons, unavailable, presentation, coverRevision,
        query, recentOnly, ::launchGame, onOpenGame, returningGame, haptics = libraryHaptics,
        gamepad = gamepad, navigationEnabled = navigationEnabled, highlightFocus = highlightFocus,
        reel = libraryView == LibraryView.REEL, favorites = favorites, onIndex = onDrumIndex)
    } else {
      val covers = libraryView.isCoverGrid
      val showcase = libraryView == LibraryView.SHOWCASE
      val scale = LocalDensity.current.fontScale
      val hints = !covers && gamepad.connected && maxWidth >= 520.dp * scale && maxHeight >= 330.dp * scale
      val footer = if (hints) 28.dp * scale else 0.dp
      val compact = if (covers) null else compactLayout(maxWidth.value, (maxHeight - footer).value, scale)
      val positionByUri = remember(games, hints) {
        if (hints) games.mapIndexed { i, game -> game.uri to i }.toMap() else emptyMap()
      }
      val ordered = remember(games, compact?.columns, compact?.rows) { compact?.arrange(games) ?: games }
      val focusScale = if (showcase) 1.025f else if (covers) 1.045f else 1f
      val gridFocus = rememberLibraryGridFocus(gamepad, gridState, ordered, navigationEnabled, recentOnly, focusScale,
        games, ::launchGame)
      val input = LocalInputModeManager.current
      // Preserve the actual game across a window reflow, even when its visual index changes.
      val viewport = maxWidth to maxHeight
      var previous by remember(libraryView, query) { mutableStateOf(viewport to compact) }
      LaunchedEffect(viewport, compact, query) {
        val changed = previous != (viewport to compact)
        previous = viewport to compact
        if (!changed || returningGame != null || !navigationEnabled || !highlightFocus) return@LaunchedEffect
        val uri = gridFocus.selection ?: gridFocus.lastSelected ?: return@LaunchedEffect
        val index = ordered.indexOfFirst { it.uri == uri }
        if (index >= 0) {
          withFrameNanos { }
          if (!gridState.isCardFullyVisible(index, focusScale)) gridState.scrollToItem(index)
          gridFocus.focus(uri)
        }
      }
      LaunchedEffect(restoreReady, controlsAvailable, returningGame, ordered) {
        if (!restoreReady || !controlsAvailable || returningGame == null) return@LaunchedEffect
        val index = ordered.indexOfFirst { it.uri.toString() == returningGame }
        if (index < 0) return@LaunchedEffect
        val anchor = ordered.indexOfFirst { it.uri.toString() == returnPosition?.anchor }
        if (anchor >= 0) gridState.scrollToItem(anchor, checkNotNull(returnPosition).offset)
        if (!gridState.isCardFullyVisible(index, focusScale)) gridState.scrollToItem(index)
        if (returnPosition?.keyboard == true && gamepad.connected) input.requestInputMode(InputMode.Keyboard)
        if (input.inputMode == InputMode.Keyboard) gridFocus.focus(ordered[index].uri)
        onRestored()
      }
      val revealCard = remember(focusScale) { LibraryCardBringIntoView(focusScale) }
      val focusScroll = if (highlightFocus) revealCard else LocalBringIntoViewSpec.current
      CompositionLocalProvider(LocalBringIntoViewSpec provides focusScroll) {
        @Composable
        fun Grid() {
          LibraryGrid(ordered, favorites, compact, info, icons, unavailable, ::launchGame, onOpenGame, coverSize, presentation, coverRevision,
            gridState, libraryHaptics, covers, gridFocus, highlightFocus, focusScale, showcase)
        }
        if (showcase) {
          val preview = launchFor?.uri ?: gridFocus.selection ?: gridFocus.lastSelected?.takeIf {
            gridFocus.artwork.containsKey(it)
          }
          val selected = games.firstOrNull { it.uri == preview }
            ?: games.firstOrNull { it.uri.toString() == returningGame }
            ?: games.getOrElse(gridState.firstVisibleItemIndex) { games.first() }
          LibraryShowcase(selected, gridFocus.artwork[selected.uri], icons[selected.uri],
            selected.uri in unavailable, { launchGame(selected) }, { Grid() })
        } else if (hints) Column(Modifier.fillMaxSize()) {
          Box(Modifier.weight(1f)) { Grid() }
          Row(Modifier.fillMaxWidth().height(footer).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            val position = positionByUri[gridFocus.selection] ?: -1
            if (position >= 0) Text(stringResource(R.string.ui_carousel_position, position + 1, games.size),
              style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!recentOnly && games.size > 1) Text("L2 / R2  " + stringResource(R.string.ui_carousel_letters),
              style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
              maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            else Spacer(Modifier.weight(1f))
            Text("A  " + stringResource(R.string.ui_library_play), style = MaterialTheme.typography.labelMedium)
            Text("Y  " + stringResource(R.string.game_details_title), style = MaterialTheme.typography.labelMedium)
          }
        } else Grid()
      }
    }
    if (navigationEnabled) LibraryLetterHint(gamepad, Modifier.align(Alignment.Center))
  }
  unavailableGame?.let { game ->
    AlertDialog(onDismissRequest = { unavailableGame = null }, title = { Text(game.title) },
      text = { Text(stringResource(R.string.library_source_offline_hint)) },
      confirmButton = { TextButton(onClick = { unavailableGame = null }) { Text(stringResource(android.R.string.ok)) } })
  }
  launchFor?.let { game ->
    GameLaunchDialog(
      game = game,
      disc = info[game.uri],
      resolveDisc = resolveDisc,
      onLaunch = onLaunch,
      onLoadState = onLoadState,
      onDismiss = { launchFor = null },
      autoResume = presentation.launchMode == LibraryLaunchMode.RESUME,
    )
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryGrid(
  games: List<Game>, favorites: Set<String>, compact: CompactLayout?,
  info: Map<Uri, DiscInfo>, icons: Map<Uri, ImageBitmap>, unavailable: Set<Uri>,
  launchGame: (Game) -> Unit, onOpenGame: (Game, DiscInfo?) -> Unit, coverSize: Int,
  presentation: LibraryPresentation, coverRevision: Int, gridState: LazyGridState,
  libraryHaptics: Boolean, covers: Boolean, gridFocus: LibraryGridFocus, highlightFocus: Boolean,
  focusScale: Float, showcase: Boolean,
) {
  val configuration = LocalConfiguration.current
  val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
  val context = LocalContext.current
  // Classify 4:3 using the whole window, independent of system bars and keyboard visibility.
  val screenAspect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
    val bounds = context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
    bounds.width().toFloat() / bounds.height().coerceAtLeast(1)
  } else configuration.screenWidthDp.toFloat() / configuration.screenHeightDp.coerceAtLeast(1)
  val catalogue by produceState<Map<Long, GameSynopses.Entry>>(emptyMap(), covers) {
    value = if (covers) emptyMap() else GameSynopses.load(context.cacheDir)
  }
  val colors = MaterialTheme.colorScheme
  val shape = if (covers) RoundedCornerShape(3.dp) else RoundedCornerShape(7.dp)
  val edgePadding = 16.dp
  val rowGap = if (covers) 10.dp else 2.dp
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val balancedLandscape = landscape && screenAspect in 1.2f..1.45f && maxWidth >= 420.dp
    val columns = when {
      compact != null -> GridCells.Fixed(compact.columns)
      showcase -> GridCells.Fixed(minOf(5 - coverSize, (maxWidth / 76.dp).toInt().coerceAtLeast(2)))
      balancedLandscape -> GridCells.Fixed(5 - coverSize)
      else -> GridCells.Adaptive(listOf(112, 144, 184)[coverSize].dp)
    }
    // Reserve room for the cover and its focus enlargement in short landscape layouts.
    val availableHeight = maxHeight - edgePadding * 2
    val focusedRow = availableHeight / focusScale - 16.dp
    val rows = when {
      showcase && landscape -> minOf(4 - coverSize, (availableHeight / 100.dp).toInt().coerceAtLeast(1))
      balancedLandscape && coverSize < 2 -> 2
      else -> 1
    }
    val coverHeight = if (rows > 1) minOf(focusedRow, (availableHeight - rowGap * (rows - 1)) / rows)
      else focusedRow
    val coverMaxWidth = coverHeight.coerceAtLeast(1.dp) * (2f / 3f)
    val launching = LocalLibraryLaunchTransition.current?.active != null
    LazyVerticalGrid(
      columns = columns,
      state = gridState,
      modifier = Modifier.fillMaxSize().then(if (highlightFocus && !launching)
        Modifier.libraryOutline(gridState, gridFocus, games, focusScale, coverMaxWidth, colors.primary, showcase,
          if (covers) null else colors.primaryContainer)
        else Modifier),
      contentPadding = PaddingValues(horizontal = edgePadding, vertical = if (covers) edgePadding else 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(rowGap),
    ) {
      itemsIndexed(games, key = { _, game -> game.uri.toString() }) { index, game ->
        val disc = info[game.uri]
        val selected = gridFocus.selection == game.uri
        val highlighted = selected && highlightFocus
        val revealCard = remember { BringIntoViewRequester() }
        LaunchedEffect(highlighted, index, focusScale) {
          if (highlighted && gridFocus.rowMove == null) {
            withFrameNanos { }
            if (!gridState.isCardFullyVisible(index, focusScale)) revealCard.bringIntoView()
          }
        }
        val returnFocus = remember { FocusRequester() }
        gridFocus.register(game.uri, returnFocus)
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val cardWidth = if (covers) Modifier.widthIn(max = coverMaxWidth) else Modifier
        Box(Modifier.zIndex(if (highlighted) 1f else 0f), contentAlignment = Alignment.TopCenter) {
          Column(
            Modifier
              .then(cardWidth)
              .focusRequester(returnFocus)
              .fillMaxWidth()
              .bringIntoViewRequester(revealCard)
              .onFocusChanged {
                if (it.isFocused) {
                  gridFocus.current = game.uri
                  gridFocus.lastSelected = game.uri
                }
                else if (gridFocus.current == game.uri) gridFocus.current = null
              }
              .then(if (covers) Modifier.semantics { contentDescription = game.title } else Modifier)
              // A controller's Y or Select (sent as Menu) opens the game details.
              .onKeyEvent { e ->
                if (e.key != Key.ButtonY && e.key != Key.Menu) return@onKeyEvent false
                if (e.type == KeyEventType.KeyUp) onOpenGame(game, disc)
                true
              }
              .combinedClickable(
                interactionSource = interaction,
                indication = if (covers) null else LocalIndication.current,
                hapticFeedbackEnabled = libraryHaptics,
                onClick = { gridFocus.lastSelected = game.uri; launchGame(game) },
                onLongClick = { onOpenGame(game, disc) },
              )
              .then(if (covers) Modifier.libraryCardFeedback(highlightFocus, selected, focusScale, pressed) else Modifier)
              .clip(shape),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            if (covers) {
              val art = rememberGameCover(game, disc, presentation, coverRevision)
              DisposableEffect(game.uri, art, gridFocus) {
                if (art != null) gridFocus.artwork[game.uri] = art
                onDispose { gridFocus.artwork.remove(game.uri) }
              }
              Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                GameCover(icons[game.uri], art, Modifier.fillMaxSize(), game.uri, game.title)
                if (game.uri in unavailable) Box(Modifier.align(Alignment.BottomCenter)
                  .background(colors.surface.copy(alpha = .92f))) { OfflineGameLabel() }
              }
            } else {
              val rowHeight = checkNotNull(compact).rowHeight.dp
              val genre = catalogue[disc?.titleId]?.genre
              val subtitle = remember(game, disc, genre, configuration.locales) {
                genre?.takeIf { it.isNotBlank() } ?: when {
                  game.sizeBytes > 0 -> Formatter.formatShortFileSize(context, game.sizeBytes)
                  disc != null && disc.titleId != 0L -> disc.titleIdText
                  else -> game.relativePath
                }
              }
              Row(Modifier.fillMaxWidth().height(rowHeight).drawWithContent {
                if (!highlighted) drawLine(colors.outlineVariant, Offset(50.dp.toPx(), size.height),
                  Offset(size.width, size.height), 1.dp.toPx())
                drawContent()
              }.padding(start = 11.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GameCover(game, disc, icons[game.uri], presentation, coverRevision,
                  Modifier.height((rowHeight - 6.dp).coerceAtMost(54.dp)).aspectRatio(2f / 3f))
                Column(Modifier.weight(1f)) {
                  Text(game.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                  val offline = game.uri in unavailable
                  Text(if (offline) stringResource(R.string.library_source_offline) else subtitle,
                    fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (offline) colors.error else if (highlighted) colors.primary else colors.onSurfaceVariant)
                }
                if (LibraryOrganization.key(disc) in favorites) Icon(Icons.Filled.Star,
                  stringResource(R.string.library_favorites), tint = colors.primary, modifier = Modifier.size(18.dp))
              }
            }
          }
        }
      }
    }
  }
}

/** Converting a dump to an XISO: the question, the progress, the outcome. */
@Composable
private fun ConversionDialog(c: Conversion, vm: LibraryViewModel) {
  val context = LocalContext.current
  val title = c.game.title
  when (c.phase) {
    Conversion.Phase.CONFIRM -> ConfirmDialog(
      title = stringResource(R.string.library_convert_title),
      text = stringResource(R.string.library_convert_message, title, c.output, XisoConverter.ORIGINALS_FOLDER),
      confirm = stringResource(R.string.library_convert_action),
      onConfirm = vm::startConversion,
      onDismiss = vm::dismissConversion,
    )
    Conversion.Phase.RUNNING -> {
      // The screen stays on: leaving the app mid-conversion risks it being stopped.
      val view = LocalView.current
      DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
      }
      AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.library_converting)) },
        text = {
          Column {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            ProgressBlock(
              fractionOf(c.done, c.total),
              if (c.total > 0) {
                stringResource(
                  R.string.library_convert_progress,
                  Formatter.formatShortFileSize(context, c.done),
                  Formatter.formatShortFileSize(context, c.total),
                )
              } else null,
            )
          }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = vm::cancelConversion) { Text(stringResource(android.R.string.cancel)) } },
      )
    }
    Conversion.Phase.DONE -> AlertDialog(
      onDismissRequest = vm::dismissConversion,
      title = { Text(stringResource(R.string.library_convert_done_title)) },
      text = {
        Text(
          if (c.originalMoved) {
            stringResource(R.string.library_convert_done, c.output, XisoConverter.ORIGINALS_FOLDER)
          } else {
            stringResource(R.string.library_convert_done_kept, c.output)
          },
        )
      },
      confirmButton = { TextButton(onClick = vm::dismissConversion) { Text(stringResource(android.R.string.ok)) } },
    )
    Conversion.Phase.FAILED -> AlertDialog(
      onDismissRequest = vm::dismissConversion,
      title = { Text(stringResource(R.string.library_convert_failed_title)) },
      text = { Text(c.error.orEmpty()) },
      confirmButton = { TextButton(onClick = vm::dismissConversion) { Text(stringResource(android.R.string.ok)) } },
    )
  }
}

/**
 * The search field, slimmer than an OutlinedTextField's 56 dp
 * minimum. A controller's d-pad passes through it (sideways too while it's empty) and its A opens
 * the keyboard: the focus alone doesn't, which would cover the screen on the way to the buttons
 * beside it; a tap does. It is the state-based field: the value-based one opens the keyboard on any
 * focus.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchField(state: TextFieldState, modifier: Modifier = Modifier,
  compact: Boolean = false, showHint: Boolean = true, openOnShow: Boolean = false) {
  val interaction = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(22.dp)
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  // A pressed: the keyboard on focus, which starts the field's input session now; off as it leaves
  var typing by remember { mutableStateOf(openOnShow) }
  val field = remember { FocusRequester() }
  LaunchedEffect(openOnShow) {
    if (openOnShow) {
      field.requestFocus()
      keyboard?.show()
    }
  }
  var focused by remember { mutableStateOf(false) }
  val searchHint = stringResource(R.string.library_search_hint)
  BasicTextField(
    state = state,
    modifier = modifier
      .height(44.dp).focusRequester(field)
      .then(if (compact) Modifier.semantics { contentDescription = searchHint } else Modifier)
      .onFocusChanged {
        focused = it.isFocused
        if (!it.isFocused) typing = false
      }
      .onPreviewKeyEvent { e ->
        val direction = when (e.key) {
          Key.DirectionUp -> FocusDirection.Up
          Key.DirectionDown -> FocusDirection.Down
          Key.DirectionLeft -> FocusDirection.Left.takeIf { state.text.isEmpty() }
          Key.DirectionRight -> FocusDirection.Right.takeIf { state.text.isEmpty() }
          Key.DirectionCenter, Key.ButtonA -> {
            if (e.type == KeyEventType.KeyUp) {
              typing = true
              keyboard?.show() // its session open already (the keyboard closed by back): shown again
            }
            return@onPreviewKeyEvent true
          }
          else -> null
        } ?: return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyDown) focus.moveFocus(direction)
        true
      },
    keyboardOptions = KeyboardOptions(showKeyboardOnFocus = typing),
    lineLimits = TextFieldLineLimits.SingleLine,
    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
    interactionSource = interaction,
    decorator = { innerTextField ->
      if (compact) {
        val colors = MaterialTheme.colorScheme
        Row(Modifier.fillMaxSize().border(if (focused) 2.dp else 1.dp,
          if (focused) colors.primary else colors.outline, shape).padding(horizontal = 8.dp),
          verticalAlignment = Alignment.CenterVertically) {
          Icon(Icons.Filled.Search, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
          Spacer(Modifier.width(4.dp))
          Box(Modifier.weight(1f)) {
            if (showHint && state.text.isEmpty()) Text(searchHint, maxLines = 1, overflow = TextOverflow.Ellipsis,
              style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            innerTextField()
          }
        }
      } else SearchDecoration(state.text.toString(), innerTextField, interaction, shape)
    },
  )
}

/** The search field's outline, icon and placeholder, as an outlined text field's. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchDecoration(
  query: String,
  innerTextField: @Composable () -> Unit,
  interaction: MutableInteractionSource,
  shape: Shape,
) {
  OutlinedTextFieldDefaults.DecorationBox(
    value = query,
    innerTextField = innerTextField,
    enabled = true,
    singleLine = true,
    visualTransformation = VisualTransformation.None,
    interactionSource = interaction,
    placeholder = {
      Text(stringResource(R.string.library_search_hint), style = MaterialTheme.typography.bodyMedium)
    },
    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
    contentPadding = PaddingValues(start = 4.dp, end = 16.dp),
    container = {
      OutlinedTextFieldDefaults.Container(
        enabled = true,
        isError = false,
        interactionSource = interaction,
        shape = shape,
      )
    },
  )
}

/** A previously scanned game whose source is currently unavailable. */
@Composable
internal fun OfflineGameLabel() {
  Text(stringResource(R.string.library_source_offline), style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.error)
}

@Composable
private fun Message(text: String, action: @Composable () -> Unit = {}) {
  // Inside the pull-to-refresh box: a scrollable column so the gesture still works.
  LazyColumn(
    Modifier.fillMaxSize(),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.width(320.dp),
      )
      action()
    }
  }
}
