package com.rfandango.haku_x

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameSources
import com.rfandango.haku_x.data.NetworkBoot
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.GameShortcuts
import com.rfandango.haku_x.data.LibraryLaunchMode
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.data.XboxDisc
import com.rfandango.haku_x.ui.library.GameLaunchDialog
import com.rfandango.haku_x.ui.library.LibraryLaunchOverlay
import com.rfandango.haku_x.ui.library.LibraryLaunchTransition
import com.rfandango.haku_x.ui.library.LocalLibraryLaunchTransition
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.GameSetting
import com.rfandango.haku_x.data.XboxMemory
import com.rfandango.haku_x.data.PreviousVersion
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.Storage
import com.rfandango.haku_x.data.hdd.Dashboard
import com.rfandango.haku_x.data.hdd.HddStore
import com.rfandango.haku_x.input.InputCapture
import com.rfandango.haku_x.online.RoomClient
import com.rfandango.haku_x.online.RoomControlService
import com.rfandango.haku_x.online.RoomMembership
import com.rfandango.haku_x.online.RoomInviteLinks
import com.rfandango.haku_x.online.RoomPanelRequest
import com.rfandango.haku_x.online.RoomRun
import com.rfandango.haku_x.online.RoomVoice
import com.rfandango.haku_x.ui.HakuXApp
import com.rfandango.haku_x.ui.theme.AppTheme
import com.rfandango.haku_x.ui.theme.HakuXTheme
import com.rfandango.haku_x.ui.theme.appInDarkTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import android.os.SystemClock
import android.os.Handler
import android.os.Looper

/**
 * The app's one screen host (Compose: setup, library, settings), and the
 * entry for frontends that launch a game directly (a VIEW intent with the
 * image, or a rom_path extra): those go straight to the core.
 */
class LauncherActivity : ComponentActivity() {
  private val menuAudio by lazy { MenuAudio(this) }
  override fun attachBaseContext(base: android.content.Context) {
    super.attachBaseContext(com.rfandango.haku_x.data.UiLanguage.wrap(base))
  }
  private data class Launch(val uri: Uri, val path: String?, val title: String?, val external: Boolean,
    val state: String? = null, val ramMb: Int? = null, val expectedGameKey: String? = null, val thumbnail: File? = null,
    val online: RoomRun? = null)
  private data class MemoryMismatch(val game: Game, val store: SaveStateStore, val slot: Int,
    val current: Int, val required: Int)
  private data class ShortcutLaunch(val game: Game, val disc: DiscInfo, val mode: LibraryLaunchMode)
  private data class OlderState(val game: Game, val store: SaveStateStore, val slot: Int)
  private var olderState by mutableStateOf<OlderState?>(null)
  private var memoryMismatch by mutableStateOf<MemoryMismatch?>(null)
  private var shortcutLaunch by mutableStateOf<ShortcutLaunch?>(null)
  private var shortcutJob: Job? = null
  private var incomingRoom by mutableStateOf<RoomPanelRequest?>(null)
  private var roomMembership by mutableStateOf<RoomMembership?>(null)
  private var roomVoice by mutableStateOf<RoomVoice?>(null)
  private var roomBound = false
  private val roomConnection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
      val binding = binder as RoomControlService.LibraryBinding
      roomMembership = binding.rooms
      roomVoice = binding.roomVoice
    }

    override fun onServiceDisconnected(name: ComponentName) {
      roomMembership = null
      roomVoice = null
    }
  }
  private var preparing by mutableStateOf<GameSources.Progress?>(null)
  private var choices by mutableStateOf<List<GameSources.Choice>?>(null)
  private var preparationError by mutableStateOf<String?>(null)
  private var pending: Launch? = null
  private var preparationJob: Job? = null
  private val libraryLaunch = LibraryLaunchTransition()
  private var appFullscreen by mutableStateOf(false)
  private val fullscreenListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key == null || key == AppPrefs.KEY_FULLSCREEN) applyFullscreen()
  }

  private fun prepareLaunch(request: Launch, selection: String? = null) {
    if (preparationJob?.isActive == true) {
      request.online?.done()
      return
    }
    pending = request
    choices = null
    preparationError = null
    preparing = GameSources.Progress()
    val transition = if (request.external) null
      else libraryLaunch.begin(request.uri, animateCover = ValueAnimator.areAnimatorsEnabled())
    preparationJob = lifecycleScope.launch {
      var opened = false
      try {
        val result = withContext(Dispatchers.IO) {
          val running = currentCoroutineContext()
          val main = Handler(Looper.getMainLooper())
          var last = 0L
          GameSources.prepare(this@LauncherActivity, request.uri, selection, { update ->
            val now = SystemClock.elapsedRealtime()
            if (now - last >= 100) {
              last = now
              main.post { if (running.isActive && preparing != null) preparing = update }
            }
          }, { !running.isActive })
        }
        preparing = null
        when (result) {
          is GameSources.Result.Choose -> choices = result.choices
          is GameSources.Result.Ready -> {
            val network = NetworkBoot.decode(result.networkDisc)
            if (request.state != null && !File(request.state).isFile) {
              preparationError = getString(R.string.library_launch_no_state)
            } else if (network != null && request.expectedGameKey != null && network.key != request.expectedGameKey) {
              preparationError = getString(R.string.network_disc_changed)
            } else {
              if (request.state != null) {
                val held = RelaunchActivity.heldFrame(this@LauncherActivity)
                if (transition == null && request.thumbnail != null) {
                  runCatching { request.thumbnail.copyTo(held, overwrite = true) }.onFailure { held.delete() }
                } else held.delete()
              }
              val libraryCover = transition?.let { withContext(Dispatchers.IO) { it.encodeCover() } }
              transition?.finish(keepCover = libraryCover != null)
              opened = startCore(request.uri, request.path, request.title, request.external, request.state,
                request.ramMb, result.networkDisc, animatedLaunch = transition != null, libraryCover = libraryCover,
                online = request.online)
            }
          }
        }
      } catch (_: CancellationException) {
        preparing = null
      } catch (e: Exception) {
        preparing = null
        Log.e(TAG, "Game preparation failed", e)
        if (currentCoroutineContext().isActive) {
          preparationError = e.message ?: e.toString()
        }
      } finally {
        if (!opened && choices == null) request.online?.done()
        if (!opened) libraryLaunch.clear(transition)
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (RoomClient.origin.isNotEmpty()) {
      roomBound = bindService(Intent(this, RoomControlService::class.java).setAction(RoomControlService.LIBRARY),
        roomConnection, BIND_AUTO_CREATE)
      savedInstanceState?.getString(STATE_ROOM_INVITE)?.takeIf(RoomInviteLinks::validToken)?.let {
        incomingRoom = RoomPanelRequest(token = it)
      }
    }
    val roomOpened = openOnlineInvite() || incomingRoom != null
    runCatching { com.rfandango.haku_x.data.CompatibilityReportJob.schedule(this) }
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.RESUMED) {
        while (isActive) {
          com.rfandango.haku_x.data.CloudGameDataJob.schedule(this@LauncherActivity)
          withContext(Dispatchers.IO) {
            runCatching { com.rfandango.haku_x.data.CloudSaves.sync(this@LauncherActivity) }
              .onFailure { Log.w(TAG, "Cloud save check deferred", it) }
          }
          delay(45_000)
        }
      }
    }
    val prefs = AppPrefs(this)
    appFullscreen = prefs.fullscreen

    val usableFolders = prefs.gamesFolders.filter { Storage.hasReadPermission(this, it) }
    val folderReady = usableFolders.isNotEmpty() || hasNetworkSources()
    val lastGame = prefs.lastGameUri
    val lastGameUsable = prefs.lastGamePath?.let { File(it).isFile } == true ||
      (lastGame != null && (Storage.hasReadPermission(this, lastGame) || folderReady))
    prefs.dropStale(lastGameUsable, usableFolders)
    Thread { HddStore(this).deleteLeftovers() }.start()
    // the first start after the update from the xemu-based release: its data comes over first
    val needsMigration = !prefs.previousMigrated && PreviousVersion(this).find() != null
    val settingsFromGame = !intent.getStringExtra(EXTRA_SETTINGS_GAME_KEY).isNullOrBlank()

    // Insignia's setup started the Setup Assistant or the dashboard, now closed: it opens again
    val openInsignia = prefs.insigniaWizardResume.also { if (it) prefs.insigniaWizardResume = false }

    AppTheme.load(this)
    var windowDark = AppTheme.isDark(this)
    windowTheme(windowDark)
    setContent {
      val dark = appInDarkTheme()
      if (dark != windowDark) {
        SideEffect {
          windowDark = dark
          windowTheme(dark)
          applyFullscreen()
        }
      }
      HakuXTheme(dark, appFullscreen) {
        val isPreparing = preparing != null
        var showProgress by remember { mutableStateOf(false) }
        LaunchedEffect(isPreparing) {
          showProgress = false
          if (isPreparing) {
            delay(400)
            showProgress = true
          }
        }
        CompositionLocalProvider(
          LocalLibraryLaunchTransition provides libraryLaunch,
          LocalMenuTick provides menuAudio::tick,
        ) {
          Box(Modifier.fillMaxSize()) {
            HakuXApp(
              initialSettingsGameKey = intent.getStringExtra(EXTRA_SETTINGS_GAME_KEY),
              initialSettingsGameTitle = intent.getStringExtra(EXTRA_SETTINGS_GAME_TITLE),
              initialSettingsGameSection = intent.getStringExtra(EXTRA_SETTINGS_GAME_SECTION),
              initialReturnGame = intent.getStringExtra(EXTRA_RETURN_GAME),
              onClose = { finish() },
              needsMigration = needsMigration && !settingsFromGame,
              needsSetup = !folderReady && !settingsFromGame,
              onLaunchGame = { game: Game ->
                startNewGame(game)
              },
              onLaunchState = { game: Game, store: SaveStateStore, slot: Int ->
                chooseSavedGame(game, store, slot)
              },
              onLaunchDashboard = {
                Log.i(TAG, "launch: the dashboard")
                /* not remembered as the last game: no disc */
                startActivity(Intent(this@LauncherActivity, NativeCoreActivity::class.java)
                  .putExtra(NativeCoreActivity.EXTRA_DVD_URI, Dashboard.URI))
                finish()
              },
              onLaunchSetup = { uri: Uri ->
                Log.i(TAG, "launch: $uri (Insignia's setup)")
                /* not a library game: not remembered as the last one */
                startActivity(Intent(this@LauncherActivity, NativeCoreActivity::class.java)
                  .putExtra(NativeCoreActivity.EXTRA_DVD_URI, uri.toString()))
                finish()
              },
              openInsignia = openInsignia,
              incomingRoom = incomingRoom,
              roomMembership = roomMembership,
              roomVoice = roomVoice,
              onRoomDismiss = { incomingRoom = null },
              onLaunchOnline = { game, run ->
                Storage.persistPermission(this@LauncherActivity, game.uri)
                prepareLaunch(Launch(game.uri, game.relativePath, game.title, false, online = run))
              },
              announceRelease = !roomOpened && !openInsignia && intent.action != GameShortcuts.ACTION &&
                intent.data == null && !intent.hasExtra("rom_path") &&
                intent.getStringExtra(EXTRA_SETTINGS_GAME_KEY).isNullOrBlank(),
            )
            shortcutLaunch?.let { (game, disc, mode) ->
              GameLaunchDialog(game, disc, ::startNewGame, ::chooseSavedGame, onDismiss = { shortcutLaunch = null },
                autoResume = mode == LibraryLaunchMode.RESUME)
            }
            olderState?.let { pendingState ->
              AlertDialog(
                onDismissRequest = { olderState = null },
                title = { Text(pendingState.game.title) },
                text = { Text(getString(R.string.state_other_build)) },
                confirmButton = { TextButton(onClick = {
                  olderState = null
                  chooseSavedGame(pendingState.game, pendingState.store, pendingState.slot, acceptOtherBuild = true)
                }) { Text(getString(R.string.state_load_anyway)) } },
                dismissButton = { TextButton(onClick = {
                  olderState = null
                  startNewGame(pendingState.game)
                }) { Text(getString(R.string.library_launch_new)) } },
              )
            }
            memoryMismatch?.let { mismatch ->
              AlertDialog(
                onDismissRequest = { memoryMismatch = null },
                title = { Text(getString(R.string.state_memory_title)) },
                text = { Text(getString(R.string.state_memory_message, mismatch.required, mismatch.current)) },
                confirmButton = { TextButton(onClick = {
                  memoryMismatch = null
                  startSavedGame(mismatch.game, mismatch.store, mismatch.slot, mismatch.required)
                }) { Text(getString(R.string.state_load_with_memory, mismatch.required)) } },
                dismissButton = { TextButton(onClick = { memoryMismatch = null }) { Text(getString(android.R.string.cancel)) } },
              )
            }
            if (isPreparing && showProgress && libraryLaunch.active == null) {
              AlertDialog(
                onDismissRequest = { preparationJob?.cancel() },
                title = { Text(getString(R.string.game_prepare_title)) },
                text = {
                  Column {
                    Text(getString(R.string.game_prepare_index))
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator()
                  }
                },
                confirmButton = { TextButton(onClick = { preparationJob?.cancel() }) { Text(getString(android.R.string.cancel)) } },
              )
            }
            choices?.let { list ->
              AlertDialog(
                onDismissRequest = { choices = null },
                title = { Text(getString(R.string.game_prepare_choose)) },
                text = {
                  Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    for (choice in list) TextButton(onClick = { pending?.let { prepareLaunch(it, choice.key) } }) { Text(choice.label) }
                  }
                },
                confirmButton = { TextButton(onClick = { choices = null }) { Text(getString(android.R.string.cancel)) } },
              )
            }
            preparationError?.let { message ->
              AlertDialog(
                onDismissRequest = { preparationError = null },
                title = { Text(getString(R.string.game_prepare_failed)) },
                text = { Text(message) },
                confirmButton = { TextButton(onClick = { preparationError = null }) { Text(getString(android.R.string.ok)) } },
              )
            }
            libraryLaunch.active?.let { animation ->
              LibraryLaunchOverlay(animation, isPreparing && showProgress) { preparationJob?.cancel() }
            }
          }
        }
      }
    }
    if (!roomOpened && !launchPinned() && folderReady) launchExternal()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    incomingRoom?.token?.let { outState.putString(STATE_ROOM_INVITE, it) }
  }

  override fun onStart() {
    super.onStart()
    getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(fullscreenListener)
    applyFullscreen()
  }

  override fun onResume() {
    super.onResume()
    if (intent.getStringExtra(EXTRA_SETTINGS_GAME_KEY).isNullOrBlank()) menuAudio.start()
  }

  override fun onPause() {
    menuAudio.stop()
    super.onPause()
  }

  override fun onStop() {
    roomVoice?.talk(false)
    getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(fullscreenListener)
    super.onStop()
  }

  override fun onDestroy() {
    if (roomBound) unbindService(roomConnection)
    super.onDestroy()
  }

  private fun applyFullscreen() {
    val insets = WindowCompat.getInsetsController(window, window.decorView)
    val bars = WindowInsetsCompat.Type.systemBars()
    appFullscreen = AppPrefs(this).fullscreen
    if (appFullscreen) {
      insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      insets.hide(bars)
    } else {
      insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
      insets.show(bars)
    }
  }

  /** The system bars' icons and the window behind Compose, light or dark as the app's theme is. */
  private fun windowTheme(dark: Boolean) {
    val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    window.setBackgroundDrawable(ColorDrawable(if (dark) DARK_WINDOW else Color.WHITE))
  }

  private fun startNewGame(game: Game) {
    Log.i(TAG, "launch: path=${game.relativePath} uri=${game.uri} size=${game.sizeBytes}")
    Storage.persistPermission(this, game.uri)
    prepareLaunch(Launch(game.uri, game.relativePath, game.title, false))
  }

  private fun chooseSavedGame(game: Game, store: SaveStateStore, slot: Int) {
    chooseSavedGame(game, store, slot, acceptOtherBuild = false)
  }

  private fun chooseSavedGame(game: Game, store: SaveStateStore, slot: Int, acceptOtherBuild: Boolean) {
    val header = XboxMemory.savedHeader(store.state(slot))
    if (!acceptOtherBuild && header?.fromOtherBuild(BuildConfig.VERSION_NAME) == true) {
      olderState = OlderState(game, store, slot)
      return
    }
    val configured = XboxMemory.configured(store.gameKey, GameOverrides(this, store.gameKey)[GameSetting.RAM_MB])
    val required = header?.ramMb
    if (required != null && required != configured) memoryMismatch = MemoryMismatch(game, store, slot, configured, required)
    else startSavedGame(game, store, slot, configured)
  }

  private fun startSavedGame(game: Game, store: SaveStateStore, slot: Int, memory: Int) {
    val state = store.state(slot)
    if (!state.isFile) {
      preparationError = getString(R.string.library_launch_no_state)
      return
    }
    Log.i(TAG, "launch: path=${game.relativePath} into savestate slot $slot at $memory MiB")
    Storage.persistPermission(this, game.uri)
    prepareLaunch(Launch(game.uri, game.relativePath, game.title, false, state.absolutePath, memory,
      store.gameKey, store.thumb(slot)))
  }

  /** The core runs in its own process; this one is done until the next launch. */
  private fun startCore(
    uri: Uri,
    relativePath: String?,
    title: String?,
    launchedExternally: Boolean,
    state: String? = null,
    memory: Int? = null,
    networkDisc: String? = null,
    animatedLaunch: Boolean = false,
    libraryCover: ByteArray? = null,
    online: RoomRun? = null,
  ): Boolean {
    if (com.rfandango.haku_x.data.LegacyMigration.pending(this)) {
      android.widget.Toast.makeText(this, R.string.migration_recovery_before_game, android.widget.Toast.LENGTH_LONG).show()
      return false
    }
    AppPrefs(this).rememberLaunch(uri, relativePath, title)
    LibraryPresentation(this).record(uri.toString())
    val core = Intent(this, NativeCoreActivity::class.java).apply {
      putExtra(NativeCoreActivity.EXTRA_DVD_URI, uri.toString())
      putExtra(EXTRA_LAUNCHED_EXTERNALLY, launchedExternally)
      networkDisc?.let { putExtra(NativeCoreActivity.EXTRA_NETWORK_DISC, it) }
      online?.let { putExtra(RoomRun.EXTRA, it.id) }
      if (state != null) putExtra(NativeCoreActivity.EXTRA_LOADSTATE, state)
      if (memory != null) putExtra(NativeCoreActivity.EXTRA_BOOT_RAM, memory)
      if (animatedLaunch) putExtra(NativeCoreActivity.EXTRA_ANIMATED_LIBRARY_LAUNCH, true)
      libraryCover?.let { cover ->
        putExtra(NativeCoreActivity.EXTRA_LIBRARY_COVER, cover)
        libraryLaunch.active?.let { run ->
          val w = window.decorView.width.toFloat()
          val h = window.decorView.height.toFloat()
          if (w > 0 && h > 0) {
            val r = run.origin
            putExtra(NativeCoreActivity.EXTRA_LIBRARY_ORIGIN, floatArrayOf(r.left / w, r.top / h, r.right / w, r.bottom / h))
            if (run.animateCover) putExtra(NativeCoreActivity.EXTRA_LIBRARY_STARTED, run.startedAt)
          }
        }
      }
      /* a frontend's: the game alone in the app's task (a library left in it
       * goes), so that what's under it when it closes is the frontend */
      if (launchedExternally) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      else addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
    if (launchedExternally) startActivity(core) else startActivity(core, RelaunchActivity.noTransition(this).toBundle())
    finish()
    if (!launchedExternally) RelaunchActivity.noCloseTransition(this)
    return true
  }

  /* A frontend's launch while the library is open (singleTop). */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (!openOnlineInvite() && !launchPinned() &&
      (AppPrefs(this).gamesFolders.any { Storage.hasReadPermission(this, it) } || hasNetworkSources())) {
      launchExternal()
    }
  }

  private fun openOnlineInvite(): Boolean {
    val data = intent.data ?: return false
    if (RoomClient.origin.isEmpty() || intent.action != Intent.ACTION_VIEW) return false
    val token = RoomInviteLinks.token(data.toString(), RoomClient.origin)
    if (token != null) {
      incomingRoom = RoomPanelRequest(token = token)
    } else if (data.scheme != "boxforever-online-qa" &&
      !(data.scheme.equals("https", ignoreCase = true) && data.encodedPath?.startsWith("/online/invite/") == true)) {
      return false
    }
    intent.data = null
    return true
  }

  private fun hasNetworkSources() = runCatching { NetworkFolders(this).list().isNotEmpty() }.getOrDefault(false)

  private fun launchPinned(): Boolean {
    if (intent.action != GameShortcuts.ACTION) return false
    val chosen = GameShortcuts(this).read(intent)
    if (chosen == null) {
      preparationError = getString(R.string.game_pin_shortcut_unavailable)
      return true
    }
    shortcutJob?.cancel()
    shortcutLaunch = null
    val mode = LibraryPresentation(this).launchMode
    shortcutJob = lifecycleScope.launch {
      val game = chosen.game
      val found = withContext(Dispatchers.IO) {
        XboxDisc.open(this@LauncherActivity, game.uri) {
          DiscInfo(it.titleName, it.titleId, it.version, it.regions, it.partitionOffset, null)
        }?.takeIf(chosen::matches)
      }
      if (found == null) preparationError = getString(R.string.game_pin_shortcut_unavailable)
      else if (mode == LibraryLaunchMode.START) startNewGame(game)
      else shortcutLaunch = ShortcutLaunch(game, found, mode)
    }
    return true
  }

  /** The game a frontend asked for, straight to the core; false: none asked. */
  private fun launchExternal(): Boolean {
    val external = externalGame() ?: return false
    Storage.persistPermission(this, external, write = false)
    prepareLaunch(Launch(external, null, null, true))
    return true
  }

  private fun externalGame(): Uri? {
    intent?.data?.let {
      return if (it.scheme == "file" && it.path != null) com.rfandango.haku_x.data.GameDocuments.fromPath(this, it.path!!) else it
    }
    val path = intent?.getStringExtra("rom_path") ?: return null
    return com.rfandango.haku_x.data.GameDocuments.fromPath(this, path)
  }

  /* Controllers' events to the controller settings first (InputCapture). */
  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (libraryLaunch.active != null && !event.isSystem && event.keyCode != KeyEvent.KEYCODE_BACK) return true
    if (InputCapture.dispatch(event)) return true
    if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && com.rfandango.haku_x.input.KeyboardPad.isKeyboard(event)) {
      if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
      return true
    }
    val handled = super.dispatchKeyEvent(event)
    if (handled && event.action == KeyEvent.ACTION_DOWN && when (event.keyCode) {
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_TAB,
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> true
        else -> false
      }) menuAudio.tick()
    return handled
  }

  override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
    (libraryLaunch.active != null && event.isFromSource(InputDevice.SOURCE_JOYSTICK)) ||
      InputCapture.dispatch(event) || super.dispatchGenericMotionEvent(event)

  companion object {
    const val EXTRA_SETTINGS_GAME_KEY = "settings_game_key"
    const val EXTRA_SETTINGS_GAME_TITLE = "settings_game_title"
    const val EXTRA_SETTINGS_GAME_SECTION = "settings_game_section"
    internal const val EXTRA_RETURN_GAME = "return_game"
    private const val TAG = "hakuX-library"
    private const val STATE_ROOM_INVITE = "state_room_invite"
    /** The dark theme's background (ui/theme Theme.kt), behind Compose. */
    private const val DARK_WINDOW = 0xFF121212.toInt()
    /** Set when a frontend launched the game (no library to go back to). */
    const val EXTRA_LAUNCHED_EXTERNALLY = "launched_externally"
  }
}
