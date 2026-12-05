package com.rfandango.haku_x.ui.library

import android.content.res.Configuration
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.data.LibraryOrganization
import com.rfandango.haku_x.data.LibraryView
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.Updates
import com.rfandango.haku_x.data.XisoConverter
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.common.ProgressBlock
import com.rfandango.haku_x.ui.common.fractionOf
import com.rfandango.haku_x.ui.common.rememberFocusOnShow
import com.rfandango.haku_x.ui.update.UpdateDialog

private enum class LibraryFilter { ALL, RECENT, FAVORITES, COLLECTION, NETWORK }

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
  vm: LibraryViewModel = viewModel(),
) {
  val state by vm.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val presentation = remember { LibraryPresentation(context) }
  var libraryView by remember { mutableStateOf(presentation.view) }
  val covers = libraryView == LibraryView.COVERS
  val carousel = libraryView == LibraryView.BOXES || libraryView == LibraryView.PERSPECTIVE
  var coverSize by remember { mutableIntStateOf(presentation.coverSize) }
  var carouselCoverSize by remember { mutableIntStateOf(presentation.carouselCoverSize) }
  var compactBar by remember { mutableStateOf(presentation.compactLibraryBar) }
  var filter by rememberSaveable {
    mutableStateOf(if (!state.hasLocalFolders && state.networkFolders.isNotEmpty()) LibraryFilter.NETWORK else LibraryFilter.ALL)
  }
  var selectedCollection by rememberSaveable { mutableStateOf<String?>(null) }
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
  val visibleGames = remember(state.games, state.info, state.query, state.unavailableGames, network) {
    state.visibleGames(network)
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
  val shortLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
    configuration.screenWidthDp >= 480 &&
    (configuration.screenHeightDp < 420 || configuration.screenWidthDp >= configuration.screenHeightDp * 1.95f)
  val showHeaderIcon = !shortLandscape || configuration.screenWidthDp >= 600
  val gridState = rememberLazyGridState()
  var returnTo by rememberSaveable { mutableStateOf<String?>(null) }
  val returningGame = remember { returnTo }
  fun selectFilter(next: LibraryFilter, group: String? = null) {
    if (filter != next || selectedCollection != group) gridState.requestScrollToItem(0)
    filter = next
    selectedCollection = group
  }
  if (showCollections) LibraryCollectionsDialog(vm.organization, onDismiss = { showCollections = false }, onPick = {
    selectFilter(LibraryFilter.COLLECTION, it)
    showCollections = false
  })
  var libraryMenu by remember { mutableStateOf(false) }
  var addNetwork by remember { mutableStateOf(false) }
  var manageNetwork by remember { mutableStateOf(false) }
  var coverRevision by remember { mutableIntStateOf(0) }
  var detailsRequest by remember { mutableStateOf<Game?>(null) }
  LaunchedEffect(detailsRequest) {
    val game = detailsRequest ?: return@LaunchedEffect
    val disc = vm.resolveDisc(game)
    detailsRequest = null
    returnTo = game.uri.toString()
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
    onPauseOrDispose {}
  }

  Scaffold { padding ->
    @Composable
    fun LibraryOptions() {
      Box {
        IconButton(onClick = { libraryMenu = true }) {
          Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.ui_library_options))
        }
        DropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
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
            text = { Text(stringResource(R.string.ui_library_compact_bar)) },
            leadingIcon = { Checkbox(checked = compactBar, onCheckedChange = null) },
            onClick = {
              libraryMenu = false
              compactBar = !compactBar
              presentation.compactLibraryBar = compactBar
            },
          )
          if (compactBar) {
            HorizontalDivider()
            DropdownMenuItem(text = { Text(stringResource(R.string.library_dashboard)) },
              onClick = {
                libraryMenu = false
                if (state.dashboard) onDashboard() else dashboardAsk = true
              })
            DropdownMenuItem(text = { Text(stringResource(R.string.library_refresh)) },
              onClick = { libraryMenu = false; vm.refresh() })
            if (update != null) DropdownMenuItem(text = { Text(stringResource(R.string.update_available_icon)) },
              onClick = { libraryMenu = false; updateDialog = true })
            HorizontalDivider()
            DropdownMenuItem(text = { Text(stringResource(R.string.ui_library_filter_all)) },
              leadingIcon = { RadioButton(activeFilter == LibraryFilter.ALL, onClick = null) },
              onClick = { selectFilter(LibraryFilter.ALL); libraryMenu = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.ui_library_filter_recent)) },
              leadingIcon = { RadioButton(recentOnly, onClick = null) },
              onClick = { selectFilter(LibraryFilter.RECENT); libraryMenu = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.library_favorites)) },
              leadingIcon = { RadioButton(favoritesOnly, onClick = null) },
              onClick = { selectFilter(LibraryFilter.FAVORITES); libraryMenu = false })
            DropdownMenuItem(text = { Text(collection?.name ?: stringResource(R.string.library_collections)) },
              leadingIcon = { RadioButton(collection != null, onClick = null) },
              onClick = { showCollections = true; libraryMenu = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.library_filter_network)) },
              leadingIcon = { RadioButton(activeFilter == LibraryFilter.NETWORK, onClick = null) },
              onClick = { selectFilter(LibraryFilter.NETWORK); libraryMenu = false })
          }
          HorizontalDivider()
          for (view in LibraryView.entries) {
            DropdownMenuItem(
              text = { Text(stringResource(when (view) {
                LibraryView.LIST -> R.string.ui_library_list
                LibraryView.COVERS -> R.string.ui_library_covers
                LibraryView.BOXES -> R.string.ui_library_boxes
                LibraryView.PERSPECTIVE -> R.string.ui_library_perspective
                LibraryView.DETAILS -> R.string.ui_library_details_view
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
    fun LibraryToolbar(modifier: Modifier) {
      Row(
        modifier.padding(start = 4.dp, end = 4.dp, top = if (shortLandscape || compactBar) 0.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        // the dashboard (Xbox Live's accounts): started, or installed from its zip first
        if (!compactBar) IconButton(
          onClick = { if (state.dashboard) onDashboard() else dashboardAsk = true },
          modifier = Modifier.padding(end = 4.dp),
        ) {
          Icon(Icons.Filled.Home, contentDescription = stringResource(R.string.library_dashboard))
        }
        SearchField(state.query, vm::setQuery, Modifier.weight(1f))
        // a newer release found by a check: its notes and download
        if (!compactBar && update != null) {
          IconButton(onClick = { updateDialog = true }, modifier = Modifier.padding(start = 4.dp)) {
            Icon(
              painterResource(R.drawable.ic_update),
              contentDescription = stringResource(R.string.update_available_icon),
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        }
        // the folders listed again, as a pull does (a controller can't pull)
        if (!compactBar) IconButton(onClick = vm::refresh, modifier = Modifier.padding(start = 4.dp)) {
          Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.library_refresh))
        }
        IconButton(onClick = onOpenSettings) {
          Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title))
        }
        if (compactBar) LibraryOptions()
      }
    }

    Column(Modifier.padding(padding).fillMaxSize()) {
      if (compactBar) {
        LibraryToolbar(Modifier.fillMaxWidth())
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
        FilterChip(selected = activeFilter == LibraryFilter.ALL, onClick = { selectFilter(LibraryFilter.ALL) },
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
      if (state.loading) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
          Text(if (state.toRead > 0) stringResource(R.string.library_loading_discs, state.read, state.toRead)
            else stringResource(R.string.library_loading_games), style = MaterialTheme.typography.bodySmall)
          if (state.toRead > 0) androidx.compose.material3.LinearProgressIndicator(
            progress = { state.read.toFloat() / state.toRead }, modifier = Modifier.fillMaxWidth())
          else androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
      }
      PullToRefreshBox(
        isRefreshing = state.loading,
        onRefresh = vm::refresh,
        modifier = Modifier.weight(1f).fillMaxWidth().padding(top = if (shortLandscape) 0.dp else 4.dp),
      ) {
        when {
          displayedGames.isNotEmpty() -> GameList(displayedGames, state.info, state.icons, state.unavailableGames,
            onLaunch, { game, disc ->
              if (disc == null && state.loading) detailsRequest = game else {
                detailsRequest = null
                returnTo = game.uri.toString()
                onOpenGame(game, disc)
              }
            }, onLoadState, vm::resolveDisc, libraryView, coverSize, presentation, coverRevision,
            gridState, state.query, recentOnly, returningGame, carouselCoverSize, presentation.libraryHaptics,
          )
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
          recentOnly -> Message(stringResource(if (state.query.isBlank()) R.string.ui_library_recent_empty
            else R.string.ui_library_no_matches))
          (favoritesOnly || collection != null) && state.query.isBlank() -> Message(stringResource(R.string.library_group_empty))
          state.query.isNotBlank() -> Message(stringResource(R.string.ui_library_no_matches))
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
) {
  var launchFor by remember { mutableStateOf<Game?>(null) }
  var unavailableGame by remember { mutableStateOf<Game?>(null) }
  fun launchGame(game: Game) {
    when {
      game.uri in unavailable -> unavailableGame = game
      presentation.askOnLaunch -> launchFor = game
      else -> onLaunch(game)
    }
  }
  // One column in portrait, two side by side in landscape.
  val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
  val colors = MaterialTheme.colorScheme
  val shape = remember { RoundedCornerShape(12.dp) }
  val covers = libraryView == LibraryView.COVERS
  if (libraryView == LibraryView.BOXES || libraryView == LibraryView.PERSPECTIVE) {
    key(libraryView, recentOnly) {
      GameBoxCarousel(games, info, icons, unavailable, presentation, coverRevision, query, recentOnly,
        perspective = libraryView == LibraryView.PERSPECTIVE, launchGame = ::launchGame, openGame = onOpenGame,
        returningGame = returningGame, coverSize = carouselCoverSize, haptics = libraryHaptics)
    }
  } else if (libraryView == LibraryView.DETAILS) {
    LibraryDetailsView(games, info, icons, unavailable, presentation, coverRevision,
      query, recentOnly, ::launchGame, onOpenGame, returningGame, haptics = libraryHaptics)
  } else LazyVerticalGrid(
    columns = if (covers) GridCells.Adaptive(listOf(112, 144, 184)[coverSize].dp) else GridCells.Fixed(if (landscape) 2 else 1),
    state = gridState,
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    items(games, key = { it.uri.toString() }) { game ->
      val disc = info[game.uri]
      var focused by remember { mutableStateOf(false) }
      val returnFocus = rememberLibraryReturnFocus(returningGame == game.uri.toString())
      Column(
        Modifier
          .focusRequester(returnFocus)
          .fillMaxWidth()
          .clip(shape)
          .background(colors.surface)
          .border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outlineVariant, shape)
          .onFocusChanged { focused = it.isFocused }
          .then(if (covers) Modifier.semantics { contentDescription = game.title } else Modifier)
          // A controller's Y or Select (sent as Menu) opens the game details.
          .onKeyEvent { e ->
            if (e.key != Key.ButtonY && e.key != Key.Menu) return@onKeyEvent false
            if (e.type == KeyEventType.KeyUp) onOpenGame(game, disc)
            true
          }
          .combinedClickable(
            hapticFeedbackEnabled = libraryHaptics,
            onClick = { launchGame(game) },
            onLongClick = { onOpenGame(game, disc) },
          )
          .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        if (covers) {
          GameCover(game, disc, icons[game.uri], presentation, coverRevision,
            Modifier.fillMaxWidth().aspectRatio(2f / 3f))
          if (game.uri in unavailable) OfflineGameLabel()
        } else {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GameCover(game, disc, icons[game.uri], presentation, coverRevision, Modifier.width(40.dp).height(60.dp))
            Column(Modifier.weight(1f).padding(end = 4.dp)) {
              Text(game.title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
              if (game.uri in unavailable) OfflineGameLabel()
            }
          }
        }
      }
    }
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
    )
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
 * The search field (query: its text to start with), slimmer than an OutlinedTextField's 56 dp
 * minimum. A controller's d-pad passes through it (sideways too while it's empty) and its A opens
 * the keyboard: the focus alone doesn't, which would cover the screen on the way to the buttons
 * beside it; a tap does. It is the state-based field: the value-based one opens the keyboard on any
 * focus.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
  val interaction = remember { MutableInteractionSource() }
  val shape = RoundedCornerShape(22.dp)
  val state = rememberTextFieldState(query)
  val change by rememberUpdatedState(onQueryChange)
  LaunchedEffect(state) {
    snapshotFlow { state.text.toString() }.collect { change(it) }
  }
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  // A pressed: the keyboard on focus, which starts the field's input session now; off as it leaves
  var typing by remember { mutableStateOf(false) }
  BasicTextField(
    state = state,
    modifier = modifier
      .height(44.dp)
      .onFocusChanged { if (!it.isFocused) typing = false }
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
    decorator = { innerTextField -> SearchDecoration(state.text.toString(), innerTextField, interaction, shape) },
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

/** The library refreshing: the folder listed, then the discs not read before. */
@Composable
private fun OfflineGameLabel() {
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
