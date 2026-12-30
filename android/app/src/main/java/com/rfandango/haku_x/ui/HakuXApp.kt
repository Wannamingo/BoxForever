package com.rfandango.haku_x.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rfandango.haku_x.ui.library.LibraryViewModel
import com.rfandango.haku_x.ui.library.GameDetailsScreen
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.rfandango.haku_x.BuildConfig
import com.rfandango.haku_x.GpuDriverHelper
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.Updates
import com.rfandango.haku_x.ui.controllers.ControllerMappingScreen
import com.rfandango.haku_x.ui.controllers.ControllersScreen
import com.rfandango.haku_x.ui.common.ConfirmDialog
import com.rfandango.haku_x.ui.controls.ControlsEditorScreen
import com.rfandango.haku_x.ui.driver.GpuDriverScreen
import com.rfandango.haku_x.ui.hdd.HddScreen
import com.rfandango.haku_x.ui.insignia.InsigniaWizard
import com.rfandango.haku_x.ui.library.LibraryScreen
import com.rfandango.haku_x.ui.mods.ModsScreen
import com.rfandango.haku_x.ui.settings.GameSettingsScreen
import com.rfandango.haku_x.ui.settings.SettingsCategory
import com.rfandango.haku_x.ui.settings.SettingsScreen
import com.rfandango.haku_x.ui.settings.HudSettingsScreen
import com.rfandango.haku_x.ui.setup.MigrateScreen
import com.rfandango.haku_x.ui.setup.SetupScreen
import com.rfandango.haku_x.ui.update.ReleaseNotesDialog
import com.rfandango.haku_x.ui.update.releaseNotesFor
import com.rfandango.haku_x.ui.update.shouldShowReleaseNotes
import com.rfandango.haku_x.ui.update.updatedInPlace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import com.rfandango.haku_x.online.RoomConnection
import com.rfandango.haku_x.online.RoomClient
import com.rfandango.haku_x.online.RoomMembership
import com.rfandango.haku_x.online.RoomPanel
import com.rfandango.haku_x.online.RoomPanelRequest
import com.rfandango.haku_x.online.RoomRun
import com.rfandango.haku_x.online.RoomProfile
import com.rfandango.haku_x.online.RoomVoice
import kotlinx.coroutines.CancellationException

private object Routes {
  const val MIGRATE = "migrate"
  /** The migration again, from the settings: back there when done. */
  const val MIGRATE_AGAIN = "migrate_again"
  const val SETUP = "setup"
  const val LIBRARY = "library"
  const val DETAILS = "game_details?uri={uri}"
  fun details(game: Game) = "game_details?uri=${Uri.encode(game.uri.toString())}"
  const val SETTINGS = "settings"
  const val CONTROLS = "controls"

  /** One game's own layout editor: its override key. */
  const val CONTROLS_GAME = "controls_game?key={key}"

  fun controlsGame(key: String) = "controls_game?key=${Uri.encode(key)}"
  const val CONTROLLERS = "controllers"
  const val HDD = "hdd"
  const val GPU_DRIVER = "gpu_driver"
  const val HUD = "hud"
  /** Insignia's setup wizard (Xbox Live). */
  const val INSIGNIA = "insignia"
  /** One controller's mapping: its input device id. */
  const val MAPPING = "mapping/{id}?game={game}"

  fun mapping(id: Int, game: String = "") = "mapping/$id?game=${Uri.encode(game)}"
  /** One game's settings: its override key and its title. */
  const val GAME = "game?key={key}&title={title}&section={section}"

  fun game(key: String, title: String, section: String) =
    "game?key=${Uri.encode(key)}&title=${Uri.encode(title)}&section=${Uri.encode(section)}"
  /** One disc's mods and cheats: its game key and title. */
  const val MODS = "mods?key={key}&title={title}&regions={regions}&uri={uri}"

  fun mods(key: String, title: String, regions: Int, uri: Uri) =
    "mods?key=${Uri.encode(key)}&title=${Uri.encode(title)}&regions=$regions&uri=${Uri.encode(uri.toString())}"
}

/**
 * The app's screens: the first start after the update from the xemu-based release (its data brought
 * over), first-run setup, the game library, the settings, a game's settings.
 */
@Composable
internal fun HakuXApp(
  initialSettingsGameKey: String? = null,
  initialSettingsGameTitle: String? = null,
  initialSettingsGameSection: String? = null,
  initialReturnGame: String? = null,
  onClose: () -> Unit = {},
  needsMigration: Boolean,
  needsSetup: Boolean,
  onLaunchGame: (Game) -> Unit,
  /** Start a game right into one of its savestates (the library's Load state). */
  onLaunchState: (Game, SaveStateStore, Int) -> Unit,
  /** Start the dashboard (installed on C:), with no disc. */
  onLaunchDashboard: () -> Unit,
  /** Start a disc image that isn't a library game (Insignia's Setup Assistant). */
  onLaunchSetup: (Uri) -> Unit,
  /** Insignia's setup started a game that has closed: the setup opens again, over the library. */
  openInsignia: Boolean = false,
  announceRelease: Boolean = true,
  incomingRoom: RoomPanelRequest? = null,
  roomMembership: RoomMembership? = null,
  roomVoice: RoomVoice? = null,
  onRoomDismiss: () -> Unit = {},
  onLaunchOnline: (Game, RoomRun) -> Unit = { _, _ -> },
) {
  val nav = rememberNavController()
  val library: LibraryViewModel = viewModel()
  val libraryState by library.state.collectAsStateWithLifecycle()
  var roomPanel by remember { mutableStateOf<RoomPanelRequest?>(null) }
  val onlineEnabled = roomMembership != null
  val roomStatus = roomMembership?.state?.collectAsStateWithLifecycle()?.value
  val activeRoomLabel = when {
    roomStatus == null -> null
    roomStatus.connection == RoomConnection.ENDED -> R.string.online_room_membership_ended
    roomStatus.room == null -> null
    roomStatus.connection == RoomConnection.RECOVERING -> R.string.online_room_recovering
    roomStatus.room.listed && roomStatus.room.members.size > 1 -> R.string.online_catalog_player_arrived
    roomStatus.room.listed -> R.string.online_catalog_waiting
    else -> R.string.online_room_active
  }
  var settingsGameKey by rememberSaveable { mutableStateOf("") }
  var settingsGameTitle by rememberSaveable { mutableStateOf("") }
  var settingsGameSection by rememberSaveable { mutableStateOf(SettingsCategory.GRAPHICS.name) }
  var initialSettingsOpened by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(initialSettingsGameKey) {
    if (!initialSettingsOpened && !initialSettingsGameKey.isNullOrBlank()) {
      initialSettingsOpened = true
      settingsGameKey = initialSettingsGameKey
      settingsGameTitle = initialSettingsGameTitle.orEmpty()
      settingsGameSection = initialSettingsGameSection ?: SettingsCategory.GRAPHICS.name
      nav.navigate(Routes.game(settingsGameKey, settingsGameTitle, settingsGameSection)) {
        popUpTo(Routes.LIBRARY) { inclusive = true }
      }
    }
  }
  // A newer release on GitHub, looked for once as the app's screens start: told in a toast, the
  // library's update button then shows it (Updates).
  val context = LocalContext.current
  var onlineProfiles by remember { mutableStateOf(listOf(RoomProfile.halo2)) }
  var pendingFriends by remember { mutableStateOf(0) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(onlineEnabled, lifecycle, context) {
    if (!onlineEnabled) return@LaunchedEffect
    val client = RoomClient(context)
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        if (client.friendsEnrolled) {
          try {
            pendingFriends = withContext(Dispatchers.IO) { client.friendsState().pending }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            // The next poll will refresh presence and invitations after a temporary outage.
          }
        }
        delay(25_000)
      }
    }
  }
  LaunchedEffect(onlineEnabled) {
    if (onlineEnabled) try {
      onlineProfiles = withContext(Dispatchers.IO) { RoomClient(context).options().profiles }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Invitations and the room panel can refresh profiles when the service is back.
    }
  }
  LaunchedEffect(Unit) {
    Updates.checkAtStart(context)?.let {
      Toast.makeText(context, context.getString(R.string.update_toast, it.version), Toast.LENGTH_LONG).show()
    }
  }
  val start = when {
    needsMigration -> Routes.MIGRATE
    needsSetup -> Routes.SETUP
    else -> Routes.LIBRARY
  }
  LaunchedEffect(Unit) {
    if (openInsignia && start == Routes.LIBRARY) nav.navigate(Routes.INSIGNIA)
  }
  NavHost(nav, startDestination = start) {
    composable(Routes.MIGRATE) {
      MigrateScreen(onDone = {
        nav.navigate(if (needsSetup) Routes.SETUP else Routes.LIBRARY) { popUpTo(Routes.MIGRATE) { inclusive = true } }
      })
    }
    composable(Routes.SETUP) {
      SetupScreen(onDone = {
        nav.navigate(Routes.LIBRARY) { popUpTo(Routes.SETUP) { inclusive = true } }
      })
    }
    composable(Routes.LIBRARY) {
      val releaseNotes = releaseNotesFor(BuildConfig.VERSION_CODE)
      var showReleaseNotes by rememberSaveable { mutableStateOf<Boolean?>(null) }
      LaunchedEffect(Unit) {
        if (showReleaseNotes != null) return@LaunchedEffect
        if (!announceRelease) {
          showReleaseNotes = false
          return@LaunchedEffect
        }
        val prefs = AppPrefs(context)
        val previous = prefs.lastReleaseNotesVersion
        val version = BuildConfig.VERSION_CODE
        showReleaseNotes = releaseNotes != null &&
          shouldShowReleaseNotes(version, previous, updatedInPlace(context))
        if (version > previous) prefs.lastReleaseNotesVersion = version
      }
      if (showReleaseNotes == true && releaseNotes != null)
        ReleaseNotesDialog(releaseNotes) { showReleaseNotes = false }

      // once, on a Qualcomm phone running on its own driver older than Vulkan 1.3: Turnip recommended
      var turnipNote by remember { mutableStateOf(false) }
      LaunchedEffect(showReleaseNotes) {
        if (showReleaseNotes != false) return@LaunchedEffect
        val prefs = AppPrefs(context)
        if (!prefs.turnipNoteShown && withContext(Dispatchers.IO) { GpuDriverHelper.turnipRecommended(context) }) {
          prefs.turnipNoteShown = true
          turnipNote = true
        }
      }
      if (turnipNote) {
        ConfirmDialog(
          title = stringResource(R.string.turnip_note_title),
          text = stringResource(R.string.turnip_note_text),
          confirm = stringResource(R.string.turnip_note_open),
          dismiss = stringResource(R.string.turnip_note_later),
          onConfirm = {
            turnipNote = false
            nav.navigate(Routes.GPU_DRIVER)
          },
          onDismiss = { turnipNote = false },
        )
      }
      LibraryScreen(
        onLaunch = onLaunchGame,
        onLoadState = onLaunchState,
        onDashboard = onLaunchDashboard,
        onOpenSettings = { nav.navigate(Routes.SETTINGS) },
        onOpenGame = { game, _ -> nav.navigate(Routes.details(game)) },
        initialReturnGame = initialReturnGame,
        vm = library,
        onOnline = if (onlineEnabled) {{ roomPanel = RoomPanelRequest() }} else null,
        activeRoomLabel = activeRoomLabel,
      )
    }
    composable(Routes.DETAILS, arguments = listOf(navArgument("uri") { type = NavType.StringType })) { entry ->
      val game = libraryState.games.firstOrNull { it.uri.toString() == entry.arguments?.getString("uri") }
      val details = libraryState.info[game?.uri]
      LaunchedEffect(Unit) { library.onResume() }
      GameDetailsScreen(game, details, libraryState.icons[game?.uri], libraryState.loading,
        organization = library.organization,
        onBack = { nav.popBackStack() }, onLaunch = onLaunchGame, onLoadState = onLaunchState,
        onSettings = { selected, disc, section ->
          val key = GameOverrides.gameKey(disc?.titleId ?: 0L, disc?.version ?: 0L, selected.relativePath)
          settingsGameKey = key
          settingsGameTitle = selected.title
          settingsGameSection = section.name
          nav.navigate(Routes.game(key, selected.title, section.name))
        },
        onMods = { selected, disc ->
          nav.navigate(Routes.mods(GameOverrides.gameKey(disc.titleId, disc.version, selected.relativePath), selected.title, disc.regions, selected.uri))
        },
        onConvert = { selected -> library.askConvert(selected); nav.popBackStack() },
        onlineUnverified = onlineEnabled && details != null && onlineProfiles.none { it.titleId == details.titleId },
        onOnline = if (onlineEnabled && game != null && details != null && onlineProfiles.any { it.titleId == details.titleId }) {
          { roomPanel = RoomPanelRequest(game, titleId = details.titleId) }
        } else null,
      )
    }
    composable(
      Routes.MODS,
      arguments = listOf(
        navArgument("key") { type = NavType.StringType; defaultValue = "" },
        navArgument("title") { type = NavType.StringType; defaultValue = "" },
        navArgument("regions") { type = NavType.IntType; defaultValue = 0 },
        navArgument("uri") { type = NavType.StringType; defaultValue = "" },
      ),
    ) { entry ->
      val source = libraryState.games.firstOrNull { it.uri.toString() == entry.arguments?.getString("uri") }
      ModsScreen(
        source = source,
        disc = libraryState.info[source?.uri],
        gameKey = entry.arguments?.getString("key").orEmpty(),
        title = entry.arguments?.getString("title").orEmpty(),
        regions = entry.arguments?.getInt("regions") ?: 0,
        onBack = { nav.popBackStack() },
      )
    }
    composable(Routes.SETTINGS) {
      SettingsScreen(
        onBack = { if (!nav.popBackStack()) onClose() },
        onEditControls = { nav.navigate(Routes.CONTROLS) },
        onControllers = { nav.navigate(Routes.CONTROLLERS) },
        onHardDisk = { nav.navigate(Routes.HDD) },
        onGpuDriver = { nav.navigate(Routes.GPU_DRIVER) },
        onHudSettings = { nav.navigate(Routes.HUD) },
        onMigrate = { nav.navigate(Routes.MIGRATE_AGAIN) },
        onGameSettings = if (settingsGameKey.isBlank()) null else ({
          val route = Routes.game(settingsGameKey, settingsGameTitle, settingsGameSection)
          if (!nav.popBackStack(route, inclusive = false)) nav.navigate(route) { launchSingleTop = true }
        }),
        onInsignia = { nav.navigate(Routes.INSIGNIA) },
      )
    }
    composable(Routes.INSIGNIA) {
      InsigniaWizard(
        onBack = { nav.popBackStack() },
        onLaunchDashboard = onLaunchDashboard,
        onLaunchSetup = onLaunchSetup,
      )
    }
    composable(Routes.GPU_DRIVER) {
      GpuDriverScreen(onBack = { nav.popBackStack() })
    }
    composable(Routes.HUD) { HudSettingsScreen(onBack = { nav.popBackStack() }) }
    composable(Routes.MIGRATE_AGAIN) {
      MigrateScreen(onDone = { nav.popBackStack() })
    }
    composable(Routes.HDD) {
      HddScreen(onBack = { nav.popBackStack() })
    }
    composable(Routes.CONTROLLERS) {
      ControllersScreen(onBack = { nav.popBackStack() }, onMap = { nav.navigate(Routes.mapping(it)) })
    }
    composable(Routes.MAPPING, arguments = listOf(
      navArgument("id") { type = NavType.IntType },
      navArgument("game") { type = NavType.StringType; defaultValue = "" },
    )) { entry ->
      ControllerMappingScreen(deviceId = entry.arguments?.getInt("id") ?: -1, onBack = { nav.popBackStack() },
        gameKey = entry.arguments?.getString("game")?.takeIf { it.isNotBlank() })
    }
    composable(Routes.CONTROLS) {
      ControlsEditorScreen(onClose = { nav.popBackStack() })
    }
    composable(
      Routes.CONTROLS_GAME,
      arguments = listOf(navArgument("key") { type = NavType.StringType; defaultValue = "" }),
    ) { entry ->
      ControlsEditorScreen(
        gameKey = entry.arguments?.getString("key").orEmpty().ifEmpty { null },
        onClose = { nav.popBackStack() },
      )
    }
    composable(
      Routes.GAME,
      arguments = listOf(
        navArgument("key") { type = NavType.StringType; defaultValue = "" },
        navArgument("title") { type = NavType.StringType; defaultValue = "" },
        navArgument("section") { type = NavType.StringType; defaultValue = SettingsCategory.GRAPHICS.name },
      ),
    ) { entry ->
      val gameKey = entry.arguments?.getString("key").orEmpty()
      val section = entry.arguments?.getString("section")
      GameSettingsScreen(
        gameKey = gameKey,
        title = entry.arguments?.getString("title").orEmpty(),
        initialCategory = SettingsCategory.entries.firstOrNull { it.name == section } ?: SettingsCategory.GRAPHICS,
        onMapGamePad = { nav.navigate(Routes.mapping(it, gameKey)) },
        onBack = { if (!nav.popBackStack()) onClose() },
        onOpenGlobal = {
          if (!nav.popBackStack(Routes.SETTINGS, inclusive = false)) nav.navigate(Routes.SETTINGS) { launchSingleTop = true }
        },
        onEditControls = { nav.navigate(Routes.controlsGame(gameKey)) },
      )
    }
  }
  if (roomMembership != null) (incomingRoom ?: roomPanel)?.let { room ->
    RoomPanel(room, roomMembership, roomVoice, libraryState.games, libraryState.info.mapValues { it.value.titleId }, pendingFriends,
      onDismiss = { roomPanel = null; onRoomDismiss() }, launch = onLaunchOnline)
  }
}
