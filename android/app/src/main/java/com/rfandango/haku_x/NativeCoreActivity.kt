package com.rfandango.haku_x

import com.rfandango.haku_x.ui.PauseActionId
import com.rfandango.haku_x.ui.library.LIBRARY_FLIGHT_MS
import com.rfandango.haku_x.ui.library.libraryFlight
import androidx.compose.ui.geometry.Rect as CoverRect
import androidx.compose.ui.geometry.Size as CoverSize
import com.rfandango.haku_x.ui.PauseMenu
import com.rfandango.haku_x.ui.settings.SettingsCategory
import com.rfandango.haku_x.data.NetworkBoot
import com.rfandango.haku_x.data.NetworkDisc
import com.rfandango.haku_x.data.NetworkFolders
import com.rfandango.haku_x.data.NetworkImageChanged

import android.app.AlertDialog
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.rfandango.haku_x.online.GameRoomVoice
import com.rfandango.haku_x.online.showGameDiagnostics
import com.rfandango.haku_x.online.RoomClient
import com.rfandango.haku_x.online.RoomControlService
import com.rfandango.haku_x.online.RoomRun
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageView
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.documentfile.provider.DocumentFile
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.CheatInfo
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.EmulationSpeed
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.GameSetting
import com.rfandango.haku_x.data.CompatibilityStatus
import com.rfandango.haku_x.data.CompatibilityWebReport
import com.rfandango.haku_x.data.AutomaticCompatibilityReport
import com.rfandango.haku_x.data.ReadTimingMode
import com.rfandango.haku_x.data.XboxMemory
import com.rfandango.haku_x.data.GyroscopeMode
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.data.RacingBindings
import com.rfandango.haku_x.OnScreenController.Button as OverlayButton
import com.rfandango.haku_x.data.GameSettingsProvider
import com.rfandango.haku_x.ui.common.labelRes
import com.rfandango.haku_x.data.Logs
import com.rfandango.haku_x.data.ModCatalog
import com.rfandango.haku_x.data.CheatHints
import com.rfandango.haku_x.data.ModChoices
import com.rfandango.haku_x.data.ModRun
import com.rfandango.haku_x.data.Network
import com.rfandango.haku_x.data.PlayerSlot
import com.rfandango.haku_x.data.PostShaders
import com.rfandango.haku_x.data.SlangPresets
import com.rfandango.haku_x.data.ProblemReport
import com.rfandango.haku_x.data.HudRating
import com.rfandango.haku_x.data.PresentationMetrics
import com.rfandango.haku_x.data.FrameDiagnostics
import com.rfandango.haku_x.ui.FrameDiagnosticsGraph
import com.rfandango.haku_x.data.RunSettings
import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.TouchLookConfig
import com.rfandango.haku_x.data.TouchLookStore
import com.rfandango.haku_x.data.XboxDisc
import com.rfandango.haku_x.data.XboxTrainer
import com.rfandango.haku_x.data.XboxTrainers
import com.rfandango.haku_x.data.hdd.Dashboard
import com.rfandango.haku_x.input.PadRouter
import com.rfandango.haku_x.input.KeyboardPad
import com.rfandango.haku_x.data.HotkeyAction
import com.rfandango.haku_x.input.GameGyroscope
import com.rfandango.haku_x.overlay.OverlayEditorBar
import com.rfandango.haku_x.ui.theme.AppTheme
import java.io.File
import java.util.TimeZone
import org.libsdl.app.SDLActivity

/**
 * The QEMU-free core: libhakuxcore.so (FEX JIT, reimplemented kernel and
 * devices, the HLE GPU) on SDL3, in its own process. SDL_main gets the disc as
 * a descriptor opened here and the core's hard disk folder in app storage.
 * The on-screen controller feeds the core directly; physical gamepads come
 * through SDL3.
 */
class NativeCoreActivity : SDLActivity(), InputManager.InputDeviceListener {
  private var roomBound = false
  private var gameRoomVoice: GameRoomVoice? = null
  private var roomDiagnostics: AlertDialog? = null
  private var activeRoomRun: RoomRun? = null
  private var roomGuide: View? = null
  private var initialRoomGuide = false
  private val dismissRoomGuide = Runnable { hideRoomGuide() }
  private val waitForRoomGuide = object : Runnable {
    override fun run() {
      val run = activeRoomRun ?: return
      if (initialRoomGuide || fatalShown || activityPaused) return
      if (!nativeGetFrameShown()) {
        fpsHandler.postDelayed(this, 750)
      } else {
        initialRoomGuide = true
        showRoomGuide(run)
      }
    }
  }
  private val roomLaunchAt = android.os.SystemClock.elapsedRealtime()
  private val roomControl = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName, service: IBinder) {
      gameRoomVoice?.bind(service)
    }

    override fun onServiceDisconnected(name: ComponentName) {
      gameRoomVoice?.disconnected()
    }
  }
  override fun attachBaseContext(base: Context) {
    super.attachBaseContext(com.rfandango.haku_x.data.UiLanguage.wrap(base))
  }
  private var discArg = ""
  private var onScreenController: OnScreenController? = null
  private val overlayBridge = OverlayBridge()
  private var gyroscope: GameGyroscope? = null
  private var fpsView: TextView? = null
  private var hitchView: TextView? = null
  private var frameDiagnosticsEnabled = false
  private var frameDiagnosticsGraph: FrameDiagnosticsGraph? = null
  private var pendingFrameDiagnostics: ByteArray? = null
  private val frameDiagnosticsPoll = object : Runnable {
    override fun run() {
      val graph = frameDiagnosticsGraph ?: return
      if (graph.visibility != View.VISIBLE) return
      graph.render(FrameDiagnostics.from(nativeGetFrameDiagnostics()))
      fpsHandler.postDelayed(this, 250L)
    }
  }
  /* the settings' overlays, read as the game comes back (onResume) */
  private var fpsOn = false
  private var hudOptions = com.rfandango.haku_x.data.HudOptions()
  private val showHudMetrics get() = fpsOn && hudOptions.hasMetrics
  private var hitchesOn = false
  private val temperatures by lazy { HudTemperatureMonitor(applicationContext) }
  private val fpsHandler = Handler(Looper.getMainLooper())
  private val loupe = GameLoupe { enabled, x, y -> nativeSetLoupe(enabled, x, y) }
  private val experience by lazy { GameExperience(this, gameKey(), ::captureFrame, ::runHotkey, ::heldHotkey) }
  private var videoReplay: GameVideoReplay? = null
  private var fastForwardOwner: Int? = null
  private var menuGameSpeed = 100
  private var requestedGameSpeed = 100
  private var xboxNetworkEnabled = false
  private var rewind: GameRewind? = null
  private val stateLock = Any()
  private var exitSaving = false
  private val calibration by lazy {
    GameCalibration(this) {
      if (GameCalibration.isTrial(this)) stopLoupe()
      updateControllerVisibility()
      syncGyroscope()
      syncVideoReplay()
    }
  }
  private var calibrationRequested = false
  private var capabilitiesPublished=false
  private val compatibilitySession = java.util.UUID.randomUUID().toString()
  private val compatibilityStarted = SystemClock.elapsedRealtime()
  private var hasCompatibilitySample = false
  private var calibrationPrompted = false
  private val calibrationPrompt:Runnable=object:Runnable {
    override fun run() {
      if(calibrationPrompted || calibration.active || activityPaused || fatalShown) return
      val enabled=com.rfandango.haku_x.data.ExperienceStore(this@NativeCoreActivity).effective(gameKey())
        .enabled(com.rfandango.haku_x.data.ExperienceSetting.AUTO_PERFORMANCE)
      if(!enabled) return
      if(!nativeGetFrameShown()) { fpsHandler.postDelayed(this,1000);return }
      calibrationPrompted=true
      if(com.rfandango.haku_x.data.CalibrationStore(this@NativeCoreActivity).measured(gameKey())==null) beginCalibration()
    }
  }
  private var replayRequested = false

  private fun handleReplayRequest() {
    if (!replayRequested || activityPaused) return
    replayRequested = false
    if (calibration.active || calibration.trial || relaunchStarted || fatalShown) return
    if (videoReplay?.enabled == true) saveVideoReplay()
    else showMenuDialog(AlertDialog.Builder(this)
      .setTitle(R.string.replay_enable)
      .setMessage(R.string.ux_clip_enable_hint)
      .setPositiveButton(R.string.replay_enable) { _, _ -> toggleVideoReplay() }
      .setNegativeButton(android.R.string.cancel, null))
  }

  override fun onNewIntent(next: Intent) {
    val originalIntent=intent
    super.onNewIntent(next)
    intent=originalIntent // A request must not replace the original disc/load-state intent.
    if (next.getStringExtra(GameRestart.EXTRA_REQUEST) == gameKey()) {
      if (calibration.active || calibration.trial) {
        Toast.makeText(this, R.string.game_restart_unavailable, Toast.LENGTH_LONG).show()
      } else {
        Log.i(TAG, "restart requested from settings; current emulator settings will be read again")
        restartGame()
      }
      return
    }
    if (next.getStringExtra(GameRestart.EXTRA_REPLAY) == gameKey()) {
      replayRequested = true
      fpsHandler.post(::handleReplayRequest)
      return
    }
    if(next.getStringExtra(GameCalibration.EXTRA_REQUEST)==gameKey()) calibrationRequested=true
  }

  private fun beginCalibration() {
    if(calibration.active || !nativeStatesAvailable() || !nativeGetFrameShown() || fatalShown) return
    calibrationPrompted=true
    val store=com.rfandango.haku_x.data.CalibrationStore(this)
    store.pending()?.takeIf { it.phase !in listOf("complete","discarded") }?.let { pending ->
      showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.cal_title).setMessage(R.string.cal_pending)
        .setPositiveButton(R.string.cal_recover) { _,_ -> openCalibrationCoordinator(pending.id) }
        .setNegativeButton(android.R.string.cancel,null));return
    }
    showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.cal_title).setMessage(R.string.cal_explain)
      .setPositiveButton(R.string.cal_start) { _,_ ->
        val compatibility = compatibilityStatus() ?: return@setPositiveButton
        val progress=showMenuDialog(AlertDialog.Builder(this).setMessage(R.string.cal_checkpoint).setCancelable(false))
        val settings=RunSettings(AppPrefs(this),gameOverrides())
        val extra=com.rfandango.haku_x.data.ExperienceStore(this).effective(gameKey())
        val manual=com.rfandango.haku_x.data.GraphicsOptions(settings.renderScale,settings.fxaa,settings.upscaleFilter,settings.frameRateLimit)
        val current=if(extra.enabled(com.rfandango.haku_x.data.ExperienceSetting.AUTO_PERFORMANCE))
          store.measured(gameKey())?.options?:com.rfandango.haku_x.data.AutomaticPerformance.forDevice(this) else manual
        val key=gameKey();val title=gameName();val disc=discUri?.toString()?:intent.getStringExtra(EXTRA_DVD_URI)?:""
        val ceiling=com.rfandango.haku_x.data.AutomaticPerformance.forDevice(this).fpsLimit
        Thread {
          var session:com.rfandango.haku_x.data.CalibrationSession?=null
          val error=runCatching {
            session=store.create(key,title,disc,current,ceiling,bootRamRequested,bootReadTiming,compatibility.readProfile)
            saveCoreState(store.checkpoint(session!!.id).absolutePath)?.let { throw IllegalStateException(it) }
          }.exceptionOrNull()
          if(error!=null) session?.let { it.phase="discarded";store.write(it);store.cleanupCheckpoint(it.id) }
          runOnUiThread {
            if(error==null) openCalibrationCoordinator(session!!.id)
            else { progress.dismiss();showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.state_save_failed_title)
              .setMessage(error.message).setPositiveButton(android.R.string.ok,null)) }
          }
        }.start()
      }.setNegativeButton(android.R.string.cancel,null))
  }

  private fun openCalibrationCoordinator(id:String) {
    startActivity(Intent(this,CalibrationActivity::class.java).putExtra(GameCalibration.EXTRA_SESSION,id)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    finish();android.os.Process.killProcess(android.os.Process.myPid())
  }
  /** The overlays' redraws and the game's GPU work (the controls' and the lines below). */
  private val overlayPacer = OverlayPacer({ nativeGpuBusyMs() }, { nativeGpuGap() })
  /** The FPS and stutter lines' update waiting on overlayPacer since (uptime ms), 0: none. */
  private var linesWantedSince = 0L
  private val fpsRunnable = object : Runnable {
    override fun run() {
      if (linesWantedSince == 0L) {
        linesWantedSince = SystemClock.uptimeMillis()
      }
      if (!overlayPacer.mayDraw(linesWantedSince)) {
        fpsHandler.postDelayed(this, LINES_RETRY_MS)
        return
      }
      linesWantedSince = 0L
      experience.checkTemperature(temperatures.readings)
      if (showHudMetrics) updateHudReadings()
      hitchView?.takeIf { hitchesOn }?.let { v ->
        val hitches = nativeGetHleHitches()
        if (hitches.isNotEmpty()) {
          v.text = hitches
          if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        } else if (v.visibility != View.GONE) {
          v.visibility = View.GONE
        }
      }
      fpsHandler.postDelayed(this, FPS_INTERVAL_MS)
    }
  }

  /* A game that can't run here: the GPU driver lacks what the HLE GPU needs,
   * or the HLE GPU does not support the game. Say which and go back, instead
   * of a black screen. */
  private var fatalShown = false
  @Volatile private var networkFailure = 0
  private val networkBoot by lazy { NetworkBoot.decode(intent.getStringExtra(EXTRA_NETWORK_DISC)) }
  private var lastReportSampleAt = 0L
  private val fatalRunnable = object : Runnable {
    override fun run() {
      if (networkFailure != 0 && !fatalShown) {
        fatalShown = true
        showMenuDialog(AlertDialog.Builder(this@NativeCoreActivity)
          .setTitle(R.string.network_disc_error_title)
          .setMessage(networkFailure)
          .setCancelable(false)
          .setPositiveButton(R.string.network_disc_return) { _, _ -> exitGame() })
        return
      }
      val why = nativeGetFatal()
      if (why != null && !fatalShown) {
        if (calibration.fatal(why)) return
        fatalShown = true
        val kind = nativeGetFatalKind()
        val driver = kind == FATAL_DRIVER
        AlertDialog.Builder(this@NativeCoreActivity)
          .setTitle(
            when (kind) {
              FATAL_DRIVER -> R.string.native_fatal_title
              FATAL_STATE -> R.string.state_load_failed_title
              FATAL_GPU_LOST -> R.string.native_gpu_lost_title
              FATAL_BOOT -> R.string.native_boot_failed_title
              else -> R.string.native_incompatible_title
            }
          )
          .setMessage(
            when {
              driver -> getString(R.string.native_fatal_gpu, why)
              kind == FATAL_STATE -> why
              kind == FATAL_GPU_LOST ->
                getString(R.string.native_gpu_lost, why)
              kind == FATAL_BOOT && GpuDriverPolicy.isDriverLoadFailure(why) ->
                getString(R.string.gpu_driver_runtime_failed, why)
              kind == FATAL_BOOT -> getString(R.string.native_boot_failed, why)
              else -> getString(R.string.native_incompatible)
            }
          )
          .setCancelable(false)
          .setNeutralButton(R.string.compatibility_web_report_title) { _, _ -> showCompatibilityReport(kind) }
          .setPositiveButton(android.R.string.ok) { _, _ -> exitGame() }
          .show()
        return
      }
      /* The title quick-rebooted into another of its XBEs (XLaunchNewImage:
       * Morrowind's New Game starts morrowind.xbe): the core lives for one
       * run, so it starts again in a new process with "relaunch". */
      if (nativeGetRelaunch()) {
        if (calibration.fatal(getString(R.string.cal_scene_ended))) return
        relaunchCore()
        return
      }
      /* The title left (to the dashboard, a reboot, a shutdown): the game
       * closes, as on a console. */
      if (nativeGetQuit()) {
        if (calibration.fatal(getString(R.string.cal_scene_ended))) return
        Log.i(TAG, "the title left: closing the game")
        exitGame()
        return
      }
      nativeTakeTwinConsole()?.let(::showTwinConsole)
      if(!capabilitiesPublished && nativeGetFrameShown()) nativeRendererCapabilities()?.let { json ->
        capabilitiesPublished=true
        Thread { runCatching { com.rfandango.haku_x.data.RendererCapabilitiesStore(this@NativeCoreActivity).write(json) }
          .onFailure { Log.w(TAG,"Could not store renderer capabilities",it) } }.start()
      }
      val now = SystemClock.elapsedRealtime()
      if (now - lastReportSampleAt >= 5_000L && nativeGetFrameShown()) {
        lastReportSampleAt = now
        val values = launchSettings?.values
        ProblemReport.record(ProblemReport.Metrics.from(nativeGetProblemStats(), nativeGetPresentationStats(false)),
          values?.get(GameSetting.RENDER_SCALE.key), compatibilityStatus()?.ramMb?.toString())
        if (!dashboard && !calibration.active && menuDialogs == 0 && hasWindowFocus() &&
          !exitSaving && !relaunchStarted) rememberCompatibilityReport(true)
      }
      fpsHandler.postDelayed(this, FPS_INTERVAL_MS)
    }
  }

  /**
   * Another console on the network has this one's identity (the app's hard
   * disk copied from one device to the other: the same serial number and MAC
   * address), and neither sees the other's system link games. Said once a
   * run, with the way out: a new identity for this console (its HD key kept,
   * so its saves stay valid), from the game's start, at once.
   */
  private var twinShown = false

  private fun showTwinConsole(address: String) {
    if (twinShown) return
    twinShown = true
    Log.i(TAG, "network: the console at $address has this one's identity")
    showMenuDialog(
      AlertDialog.Builder(this)
        .setTitle(R.string.network_twin_title)
        .setMessage(getString(R.string.network_twin_message, address))
        .setPositiveButton(R.string.network_twin_renew) { _, _ -> renewIdentity() }
        .setNegativeButton(R.string.network_twin_later, null)
    )
  }

  /** The core gives the console a new identity as it next loads the EEPROM (native/kernel/ex.c eeprom_renew). */
  private fun renewIdentity() {
    val marker = File(hddDir(), "eeprom.renew")
    if (runCatching { marker.writeText("") }.isFailure) {
      Toast.makeText(this, R.string.network_twin_failed, Toast.LENGTH_LONG).show()
      return
    }
    Log.i(TAG, "network: a new identity asked; the game starts again")
    restartGame()
  }

  /** The emulated hard disk's folder (the core's <hdd>). */
  private fun hddDir() = File(filesDir, "native/hdd")

  /** The game from its start again, in a new core process (RelaunchActivity, no frame held). */
  private fun restartGame() {
    if (intent.hasExtra(RoomRun.EXTRA)) {
      requestExitGame(ExitDestination.LIBRARY)
      return
    }
    if (relaunchStarted) return
    relaunchStarted = true
    Log.i(TAG, "restart: cold start of the current disc with current settings; no savestate")
    RelaunchActivity.heldFrame(this).delete()
    startActivity(
      Intent(this, RelaunchActivity::class.java)
        .putExtra(EXTRA_DVD_URI, discUri?.toString() ?: intent.getStringExtra(EXTRA_DVD_URI))
        .putExtra(EXTRA_NETWORK_DISC, intent.getStringExtra(EXTRA_NETWORK_DISC))
        .putExtra(EXTRA_RESTART, true)
        .putExtra(EXTRA_CONTROL_SESSION, controlSession())
        .putExtra(
          LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY,
          intent.getBooleanExtra(LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY, false),
        )
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
      RelaunchActivity.noTransition(this).toBundle(),
    )
    finish()
    RelaunchActivity.noCloseTransition(this)
    android.os.Process.killProcess(android.os.Process.myPid())
  }

  override fun getLibraries(): Array<String> = arrayOf("SDL3", "hakuxcore")

  private val activeSettings by lazy { com.rfandango.haku_x.data.ActiveGameSettings(this) }
  @Volatile private var launchSettings: com.rfandango.haku_x.data.ActiveGameSettings.Session? = null
  @Volatile private var bootRam = XboxMemory.RETAIL
  @Volatile private var bootRamRequested = "auto"
  @Volatile private var bootRamSource = "auto"
  @Volatile private var bootReadTiming = ReadTimingMode.AUTO
  @Volatile private var confirmedCompatibility: CompatibilityStatus? = null

  internal fun compatibilityStatus(): CompatibilityStatus? {
    if (confirmedCompatibility == null) {
      confirmedCompatibility = CompatibilityStatus.parse(nativeCompatibilityStatus())
    }
    return confirmedCompatibility
  }

  private val publishSettings = object : Runnable {
    override fun run() {
      if (fatalShown || relaunchStarted) return
      if (GameCalibration.isTrial(this@NativeCoreActivity)) return
      val settings = launchSettings
      if (settings == null || !nativeGetFrameShown()) {
        fpsHandler.postDelayed(this, 250)
        return
      }
      val status = compatibilityStatus()
      val snapshot = settings.copy(values = settings.values + buildMap {
        put("ram_requested", bootRamRequested)
        put("ram_source", bootRamSource)
        put("read_timing_requested", bootReadTiming.id)
        if (status != null) {
          put(GameSetting.RAM_MB.key, status.ramMb.toString())
          put(GameSetting.READ_TIMING.key, status.readProfile.id)
        }
      })
      runCatching { activeSettings.publish(gameKey(), snapshot) }
        .onFailure { Log.w(TAG, "Could not publish active game settings", it) }
    }
  }

  override fun main() {
    val id = gameKey().substringBefore('.').uppercase(java.util.Locale.ROOT)
    if (!intent.hasExtra(EXTRA_LOADSTATE) && !intent.getBooleanExtra(EXTRA_RELAUNCH, false)) {
      com.rfandango.haku_x.data.CloudGameData.beforeLaunch(this, id)
    }
    try {
      com.rfandango.haku_x.data.hdd.UserDataArchive.withGuest(this) { super.main() }
    } finally {
      com.rfandango.haku_x.data.CloudGameDataJob.schedule(this)
    }
  }

  override fun getArguments(): Array<String> {
    discUri?.takeIf(NetworkFolders::isNetwork)?.let { discArg = openNetwork(it) }
    val args = mutableListOf(discArg, hddDir().absolutePath)
    /* the dashboard: C:\xboxdash.xbe with no disc (discArg "none") */
    if (dashboard) args += "dash"
    val state = intent.getStringExtra(EXTRA_LOADSTATE)
    val relaunch = intent.getBooleanExtra(EXTRA_RELAUNCH, false)
    if (state != null) {
      args += "loadstate=$state"
    } else if (relaunch) {
      args += "relaunch"
    }
    runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()?.let {
      args += "version=$it"
    }
    /* The app's settings, under this game's overrides. */
    val overrides = gameOverrides()
    val settings = RunSettings(AppPrefs(this), overrides)
    if (overrides?.get(GameSetting.READ_TIMING)?.let { ReadTimingMode.parse(it) == null } == true ||
      overrides?.get(GameSetting.RAM_MB)?.let { it != "auto" && XboxMemory.parse(it) == null } == true) {
      Log.w(TAG, "Invalid per-game compatibility setting; using Auto for this field")
    }
    val ramOverride = intent.getIntExtra(EXTRA_BOOT_RAM, 0).takeIf { it in XboxMemory.values }
    bootRamSource = when {
      state != null && ramOverride != null -> "savestate"
      relaunch && ramOverride != null -> "session"
      settings.ramRequested == "auto" -> "auto"
      else -> "manual"
    }
    bootRam = ramOverride ?: settings.ramMb
    bootRamRequested = intent.getStringExtra(EXTRA_SESSION_RAM_REQUESTED)
      ?.takeIf { it == "auto" || XboxMemory.parse(it) != null } ?: settings.ramRequested
    bootReadTiming = ReadTimingMode.parse(intent.getStringExtra(EXTRA_SESSION_READ_TIMING))
      ?: settings.readTimingMode
    val launchType = when {
      intent.hasExtra(GameCalibration.EXTRA_SESSION) -> "calibration"
      state != null -> "savestate"
      relaunch -> "guest_relaunch"
      else -> "cold"
    }
    val compatibilityId = java.util.UUID.randomUUID().toString().replace("-", "")
    Log.i("hakuX-app", "compat-v1: $compatibilityId start $bootRamRequested $bootRamSource ${bootReadTiming.id} $launchType")
    args += "ram=$bootRam"
    args += "readtiming=${bootReadTiming.id}"
    args += "compat-session=$compatibilityId"
    if (!dashboard) com.rfandango.haku_x.data.HdTexturePack.launchPath(this, gameKey())?.let {
      args += "hdtex=$it"
    }
    val experienceStore = com.rfandango.haku_x.data.ExperienceStore(this)
    val extra = experienceStore.effective(gameKey())
    val automatic = GameCalibration.options(this) ?: if (extra.enabled(com.rfandango.haku_x.data.ExperienceSetting.AUTO_PERFORMANCE))
      com.rfandango.haku_x.data.CalibrationStore(this).measured(gameKey(), bootRam, bootReadTiming)?.options
        ?: com.rfandango.haku_x.data.AutomaticPerformance.forDevice(this) else null
    args += "fpslimit=${automatic?.fpsLimit ?: settings.frameRateLimit}"
    if (automatic != null) Log.i(TAG, "automatic performance: ${GameCalibration.describe(this, automatic)}; manual settings retained")
    args += com.rfandango.haku_x.data.PostShaders.argument(extra)
    if (BuildConfig.SLANG_PRESETS) {
      SlangPresets(this).find(experienceStore.slangPreset(gameKey()))?.let { args += "slang=${it.file.path}" }
    }
    args += extra.audioArgument()
    args += extra.framingArgument()
    args += "anisotropy=${extra[com.rfandango.haku_x.data.ExperienceSetting.ANISOTROPY]}"
    args += "movie=${extra[com.rfandango.haku_x.data.ExperienceSetting.MOVIE_ASPECT]}"
    args += if(GameCalibration.isTrial(this)) "dynamic=0" else extra.dynamicArgument()
    /* Every frame presented at once, no vblank wait: on by default. */
    if (settings.uncapped) {
      args += "uncap"
    }
    /* The HLE GPU's render scale, 1-4x the title's resolution. */
    args += "scale=${com.rfandango.haku_x.data.RenderScale.format(automatic?.scale ?: settings.renderScale)}"
    // Titles using the console's widescreen or letterbox mode render for that
    // mode themselves. Hor+ is for a title running with normal Xbox video.
    val horPlus = settings.horPlusActive && discArg.isNotBlank()
    args += "aspect=${settings.aspectRatio}"
    if (horPlus) args += "horplus=1"
    /* Anti-aliasing: FXAA over each frame, and how a picture smaller than
     * the screen is scaled up (a larger one is averaged down). */
    args += "fxaa=${if (automatic?.fxaa ?: settings.fxaa) 1 else 0}"
    args += "upscale=${automatic?.upscale ?: settings.upscaleFilter}"
    args += "picture=" + com.rfandango.haku_x.data.PictureControl.entries.joinToString(",") { settings.picture(it).toString() }
    /* The console's video settings (widescreen, 480p/720p/1080i, the cable)
     * and its language. */
    args += "video=%x".format(settings.videoFlags())
    args += "vblank50=${settings.vblank50}"
    args += "vblank60=${settings.vblank60}"
    args += "avpack=${settings.avPack}"
    args += "lang=${settings.xboxLanguage()}"
    /* The console's clock (the phone's time, or as set in the settings) and
     * the phone's time zone. */
    AppPrefs(this).clockOffset?.let { args += "clock=$it" }
    args += "tz=${TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000}"
    /* Shaders compiled off the render thread (draws needing one skipped
     * meanwhile), and the ones cached built before the game starts. */
    args += "asyncpipe=${if (settings.asyncShaders) 1 else 0}"
    args += "prebuild=${if (settings.prebuildShaders) 1 else 0}"
    /* The console's network (native/net): system link with the consoles on
     * this network (their broadcasts reach it under the multicast lock), or
     * through an XLink Kai engine; the Internet through NAT, Insignia's DNS
     * server given by DHCP (Xbox Live); off, no cable. */
    val prefs = AppPrefs(this)
    val roomRequested = intent.hasExtra(RoomRun.EXTRA)
    val roomRun = if (roomRequested && state == null && !relaunch && RoomClient.origin.isNotEmpty())
      RoomRun.open(this, intent.getStringExtra(RoomRun.EXTRA)) else null
    val liveRoom = roomRun?.xboxLive == true
    if (!roomRequested || liveRoom) when (if (liveRoom) AppPrefs.NET_INSIGNIA else prefs.networkMode) {
      AppPrefs.NET_LAN -> {
        args += "net=lan"
        Network.broadcastAddress(this)?.let { args += "lanbcast=$it" }
        prefs.lanPeers.replace(" ", "").takeIf { it.isNotEmpty() }?.let { args += "lanpeers=$it" }
      }
      AppPrefs.NET_KAI -> prefs.kaiEngine.trim().takeIf { it.isNotEmpty() }?.let {
        args += "net=kai"
        args += "kai=$it"
      }
      AppPrefs.NET_INSIGNIA -> {
        args += "net=nat"
        args += "dns=${prefs.insigniaDns.trim().takeIf { AppPrefs.validInsigniaDns(it) && it.isNotEmpty() } ?: AppPrefs.INSIGNIA_DNS}"
      }
    }
    /* The game's mods (their files and XBE patches) and cheats (mods/):
     * the manifest the core reads as the disc opens. */
    val onlineDirectory = if (state == null && !relaunch) {
      if (roomRequested)
        roomRun?.takeUnless { it.xboxLive }?.directory
      else stagedOnlineM0()
    } else null
    if (onlineDirectory != null) {
      // The staged test always uses an unmodified disc. The normal mod
      // manifest can be present even when all of the bundled mods are off.
      args += "online-m0=${onlineDirectory.absolutePath}"
      Log.i(TAG, "Online: System Link transport selected")
    } else if (roomRequested && !liveRoom) {
      args += "net=off"
    } else if (!roomRequested) {
      modsArg()?.let { args += it }
      trainersArg()?.let { args += it }
    }
    /* The players with a controller plugged in at boot: player 1 and those a
     * connected controller plays as (later ones: syncPads). */
    plugged = Controllers.load(this).padMask(Controllers.connected())
    args += "pads=%x".format(plugged)
    args += "lightgun=${if (touchLightGun) 1 else 0}"
    if (BuildConfig.TRACE_APU_IDLE) {
      android.system.Os.setenv("NC_TRACE_APU_IDLE", "1", false)
    }
    /* The game's driver choice takes precedence over the application default. */
    GpuDriverHelper.init(this)
    val driverOverride = overrides?.gpuDriver
    val driver = GpuDriverHelper.driverForGame(driverOverride)
    if (driver == null && driverOverride != null && driverOverride != GpuDriverHelper.SYSTEM_DRIVER) {
      Log.w(TAG, "game GPU driver unavailable; falling back to the system driver")
    }
    val chip = GpuDriverHelper.detectedChip()
    if (driver != null && GameGraphicsCompatibility.candidate(gameKey(), chip)) {
      val libraryHash = runCatching { BundledDriverArchive.sha256(File(driver.directory, driver.library)) }.getOrNull()
      GameGraphicsCompatibility.quirks(gameKey(), chip, libraryHash, System.getenv("HAKUX_HLE_QUIRKS"),
        GpuDriverHelper.hasRuntimeDriverOverride())?.let { spec ->
        // Native defaults stay intact for all other titles, devices and driver binaries.
        android.system.Os.setenv("HAKUX_HLE_QUIRKS", spec, true)
        Log.i(TAG, "graphics compatibility: MW Black Edition / T820 / exact P77r1: $spec")
      }
    }
    if (driver != null) {
      android.util.Log.i("hakuX-app", "GPU driver package: " + if (driver.bundled) "bundled" else "imported")
      args += "vkdriver=${driver.directory}|${driver.library}|${GpuDriverHelper.hookLibDir}"
    }
    if (!GameCalibration.isTrial(this)) {
      val applied = mutableMapOf(
        GameSetting.FPS_LIMIT.key to (automatic?.fpsLimit ?: settings.frameRateLimit).toString(),
        GameSetting.FXAA.key to (automatic?.fxaa ?: settings.fxaa).toString(),
        GameSetting.UPSCALE.key to (automatic?.upscale ?: settings.upscaleFilter),
        GameSetting.ASPECT.key to settings.aspectRatio,
        GameSetting.UNCAPPED.key to settings.uncapped.toString(),
        GameSetting.HORPLUS.key to horPlus.toString(),
        GameSetting.ASYNC_SHADERS.key to settings.asyncShaders.toString(),
        GameSetting.PREBUILD_SHADERS.key to settings.prebuildShaders.toString(),
        GameSetting.SCREEN_FORMAT.key to settings.screenFormat,
        GameSetting.LANGUAGE.key to settings.language,
        GameSetting.AV_PACK.key to settings.avPack,
        GameSetting.VIDEO_480P.key to settings.video480p.toString(),
        GameSetting.VIDEO_720P.key to settings.video720p.toString(),
        GameSetting.VIDEO_1080I.key to settings.video1080i.toString(),
        GameSetting.PAL60.key to settings.pal60.toString(),
        GameSetting.VBLANK_50.key to settings.vblank50.toString(),
        GameSetting.VBLANK_60.key to settings.vblank60.toString(),
        GameSetting.TOUCH_LIGHT_GUN.key to touchLightGun.toString(),
        GameSetting.TOUCH_PROFILE.key to touchControlProfile.id,
        GameSetting.RACING_GYRO.key to racingGyro.toString(),
        GameSetting.RACING_STEERING.key to racingSteering.id,
        GameSetting.RACING_BINDINGS.key to racingBindings.encode(),
      )
      if (!extra.enabled(com.rfandango.haku_x.data.ExperienceSetting.DYNAMIC)) {
        applied[GameSetting.RENDER_SCALE.key] =
          com.rfandango.haku_x.data.RenderScale.format(automatic?.scale ?: settings.renderScale)
      }
      for (control in com.rfandango.haku_x.data.PictureControl.entries) {
        applied[control.setting.key] = settings.picture(control).toString()
      }
      launchSettings = com.rfandango.haku_x.data.ActiveGameSettings.Session(
        applied,
        if (GpuDriverHelper.hasRuntimeDriverOverride()) null else driver?.library ?: GpuDriverHelper.SYSTEM_DRIVER,
        automatic != null,
      )
    }
    return args.toTypedArray()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    /* the in-game menus (framework dialogs) light or dark, as the app's theme is */
    if (AppTheme.isDark(this)) {
      setTheme(R.style.Theme_HakuX_Game_Dark)
    }
    val controls = (savedInstanceState ?: intent.extras)?.getBundle(EXTRA_CONTROL_SESSION)
    controlsShown = controls?.takeIf { it.containsKey(SESSION_CONTROLS_SHOWN) }?.getBoolean(SESSION_CONTROLS_SHOWN)
    keyboardUsed = controls?.getInt(SESSION_KEYBOARD_DEVICE, -1)?.takeIf {
      KeyboardPad.isPhysicalKeyboard(InputDevice.getDevice(it))
    }
    discArg = openDisc()
    val key = gameKey()
    if (TouchControlProfile.availableForGame(key).size > 1) {
      val settings = GameSettingsProvider.touchSettings(this, key)
      savedTouchProfile = settings.profile
      racingGyro = settings.racingGyro
      racingSteering = settings.racingSteering
      racingBindings = settings.racingBindings
      val temporary = if (savedInstanceState == null) intent.getStringExtra(EXTRA_SESSION_TOUCH_PROFILE)
        else savedInstanceState.getString(EXTRA_SESSION_TOUCH_PROFILE)
      sessionTouchProfile = TouchControlProfile.selection(key, temporary)
    }
    Logs.startGame(this, gameName(), when {
      intent.getBooleanExtra(EXTRA_RELAUNCH, false) -> "relaunched into another XBE"
      intent.hasExtra(EXTRA_LOADSTATE) -> "loading a savestate"
      else -> "started"
    }, runCatching(::gameKey).getOrDefault(""))
    super.onCreate(savedInstanceState)
    if (RoomClient.origin.isNotEmpty()) RoomRun.open(this, intent.getStringExtra(RoomRun.EXTRA))?.let { run ->
      activeRoomRun = run
      if (BuildConfig.ONLINE_VOICE) {
        gameRoomVoice = GameRoomVoice(this).also { voice ->
          mLayout?.addView(voice.view, RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            addRule(RelativeLayout.ALIGN_PARENT_TOP)
            addRule(RelativeLayout.CENTER_HORIZONTAL)
            topMargin = (36 * resources.displayMetrics.density).toInt()
          })
        }
      }
      roomBound = bindService(Intent(this, RoomControlService::class.java)
        .setData(Uri.parse("boxforever-private://run/${run.id}")), roomControl, Context.BIND_AUTO_CREATE)
    }
    xboxNetworkEnabled = activeRoomRun != null || AppPrefs(this).networkMode != AppPrefs.NET_OFF
    if (networkBoot == null && !xboxNetworkEnabled) {
      rewind = GameRewind(this, fpsHandler, intent.getStringExtra(EXTRA_REWIND_SESSION),
        intent.getStringExtra(EXTRA_LOADSTATE), ::showMenuDialog, { done -> copyGameFrame(320, done) },
        canCapture = { !relaunching && !relaunchStarted && !exitSaving && !fatalShown &&
          !calibration.active && !calibration.trial && nativeStatesAvailable() && nativeGetFrameShown() &&
          nativeRewindAudioReady() },
        pauseChanged = ::syncPause,
        restore = { path, session -> restartInto(path, runningRamMb(), session) })
    }
    if (AppPrefs(this).networkMode == AppPrefs.NET_LAN) {
      multicastLock = Network.multicastLock(this)
    }
    fpsHandler.post(publishSettings)
    setupOnScreenController()
    mLayout?.addView(calibration.view, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT).apply {
      addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);addRule(RelativeLayout.CENTER_HORIZONTAL)
    })
    updateControllerVisibility()
    setupFpsOverlay()
    setupShaderBuildLine()
    val launchCover = intent.getByteArrayExtra(EXTRA_LIBRARY_COVER)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    if (launchCover != null) {
      showHeldFrame(null, launchCover)
    } else if (!intent.getBooleanExtra(EXTRA_ANIMATED_LIBRARY_LAUNCH, false) &&
      (intent.getBooleanExtra(EXTRA_RELAUNCH, false) || intent.hasExtra(EXTRA_LOADSTATE))) {
      showHeldFrame(intent.getStringExtra(EXTRA_LOADSTATE))
    }
    router = PadRouter(
      this,
      gameKey(),
      send = { p, o -> nativeSetPad(p, o.buttons, o.packedAnalog(), o.lx, o.ly, o.rx, o.ry) },
      rumbleOf = { p -> nativeGetRumble(p) },
      onLoupeStick = loupe::stick,
    ).also { it.reload() }
    (getSystemService(Context.INPUT_SERVICE) as InputManager).registerInputDeviceListener(this, null)
    registerGameBackCallback()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    if (sessionTouchProfile != null) outState.putString(EXTRA_SESSION_TOUCH_PROFILE, sessionTouchProfile?.id)
    outState.putBundle(EXTRA_CONTROL_SESSION, controlSession())
  }

  /**
   * The emulation stops while the activity is paused (the device suspends,
   * another app in front) or the menu is open, and goes on where it stopped
   * when neither is (nativeSetPaused).
   */
  private var activityPaused = false
  private var menuDialogs = 0
  private var nativePaused: Boolean? = null
  private var pausePending = false

  private fun heldHotkey(action: HotkeyAction, deviceId: Int, held: Boolean, fromKeyboard: Boolean = false) {
    when (action) {
      HotkeyAction.LOUPE -> setLoupeHeld(deviceId, held, fromKeyboard)
      com.rfandango.haku_x.data.HotkeyAction.REWIND_FORWARD -> {
        if (!held) {
          if (fastForwardOwner == deviceId) stopFastForward()
        } else if (rewind?.stepForward() != true && fastForwardOwner == null &&
          hasWindowFocus() && replayPlaying() && !calibration.active && nativeGetFrameShown()) {
          if (xboxNetworkEnabled) {
            Toast.makeText(this, R.string.fast_forward_offline, Toast.LENGTH_SHORT).show()
            return
          }
          fastForwardOwner = deviceId
          syncGameSpeed()
        }
      }
      else -> Unit
    }
  }

  private fun stopFastForward() {
    fastForwardOwner = null
    syncGameSpeed()
  }

  private fun syncGameSpeed() {
    val speed = when {
      xboxNetworkEnabled || activityPaused || !hasWindowFocus() || !replayPlaying() || pausePending || calibration.active -> 100
      fastForwardOwner != null -> experience.options[com.rfandango.haku_x.data.ExperienceSetting.FAST_FORWARD_SPEED]
      else -> menuGameSpeed
    }
    if (speed != requestedGameSpeed) {
      requestedGameSpeed = speed
      nativeSetGameSpeed(speed)
    }
    experience.syncFastForwardEffects(speed > 100)
    syncVideoReplay()
  }

  internal fun handleTimelineShortcut(event: KeyEvent): Boolean {
    // Keep the timeline's confirm, cancel and seek controls available for standalone presses.
    val gamepad = Controllers.isGameController(event.device)
    val direct = experience.directShortcutKey(event, gamepad, rewindOnly = true)
    val navigation = event.keyCode == KeyEvent.KEYCODE_BUTTON_A || event.keyCode == KeyEvent.KEYCODE_BUTTON_B ||
      event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
    return (gamepad || direct != null) &&
      experience.onKey(event, rewindOnly = true, directKey = direct, gamepad = gamepad,
        allowStandalone = !navigation) { }
  }

  private fun setLoupeHeld(deviceId: Int, held: Boolean, fromKeyboard: Boolean) {
    if (!held) {
      if (loupe.owner == deviceId) stopLoupe()
      return
    }
    if (loupe.owner != null || !hasWindowFocus() || !replayPlaying()) return
    val pads = router ?: return
    loupe.start(deviceId)
    if (!pads.captureLoupe(deviceId, fromKeyboard)) loupe.stop()
  }

  private fun stopLoupe() {
    val owner = loupe.owner ?: return
    loupe.stop()
    router?.releaseLoupe(owner)
  }

  private fun syncPause() {
    val want = activityPaused || menuDialogs > 0 || editorBar != null
    if (want) {
      fastForwardOwner = null
      stopLoupe()
      if (nativePaused != true) {
        onScreenController?.resetAllInputs()
        router?.releaseMacros()
        router?.releaseKeyboard()
      }
      if (touchLightGun) {
        gunPointer = -1
        nativeLightGun(GUN_CLEAR, 0f, 0f)
      }
    }
    if (nativePaused != want) {
      nativePaused = want
      pausePending = true
    }
    // Do not change the core's pause while the snapshot is quiescing its devices.
    if (pausePending && rewind?.saving != true) {
      nativeSetPaused(want)
      pausePending = false
    }
    rewind?.setPlaying(!want && !fatalShown && !relaunchStarted)
    syncFrameDiagnostics()
    syncGyroscope()
    syncGameSpeed()
  }

  private fun replayPlaying() = nativePaused != true && !calibration.trial && !fatalShown && !relaunchStarted

  private fun syncVideoReplay() {
    videoReplay?.setPlaying(replayPlaying() && requestedGameSpeed == 100)
  }

  private fun toggleVideoReplay() {
    if (Build.VERSION.SDK_INT < 29) {
      Toast.makeText(this, R.string.replay_requires_android10, Toast.LENGTH_SHORT).show()
      return
    }
    val replay = videoReplay ?: GameVideoReplay(this, gameKey()) {
      mSurface.takeIf { nativeGetFrameShown() }
    }.also { videoReplay = it }
    replay.toggle(replayPlaying() && requestedGameSpeed == 100)
  }

  private fun saveVideoReplay() {
    val replay = videoReplay
    if (replay != null) replay.save()
    else Toast.makeText(this, if (Build.VERSION.SDK_INT < 29) R.string.replay_requires_android10
      else R.string.replay_turn_on_first, Toast.LENGTH_SHORT).show()
  }

  private fun syncGyroscope() {
    gyroscope?.setActive(!activityPaused && menuDialogs == 0 && editorBar == null &&
      !calibration.trial && !fatalShown && hasWindowFocus() &&
      (touchControlProfile != TouchControlProfile.RACING || onScreenControlsShown()))
  }

  private fun configureGyroscope() {
    val game = gameOverrides()
    val mode = if (touchControlProfile == TouchControlProfile.RACING) {
      if (racingGyro) GyroscopeMode.STEERING else GyroscopeMode.OFF
    } else {
      game?.gyroscopeMode ?: GyroscopeMode.OFF
    }
    val current = gyroscope
    if (mode == GyroscopeMode.OFF) {
      current?.setActive(false)
      gyroscope = null
      return
    }
    gyroscope = (current ?: GameGyroscope(this, { window.decorView.display?.rotation ?: Surface.ROTATION_0 },
      overlayBridge::setGyroscope)).apply {
      if (this.mode != mode) setActive(false)
      this.mode = mode
      racingResponse = touchControlProfile == TouchControlProfile.RACING
      sensitivity = game?.gyroscopeSensitivity ?: 100
    }
  }

  /**
   * A dialog of the menu (the menu, Controllers, a player's controller): the
   * emulation stops while one is open. The next one opens before the one
   * chosen from closes, so the game stays stopped from one to the next.
   */
  private fun showMenuDialog(b: AlertDialog.Builder): AlertDialog = showMenuDialog(b) {}

  private fun showMenuDialog(b: AlertDialog.Builder, cleanup: () -> Unit): AlertDialog {
    menuDialogs++
    syncPause()
    b.setOnDismissListener {
      cleanup()
      menuDialogs--
      syncPause()
    }
    return b.show()
  }

  /** Savestates (push-buffer mode): the menu's Save state and Load state. */
  private val saveStates by lazy {
    SaveStates(
      this,
      gameKey(),
      gameName(),
      discUri?.toString() ?: intent.getStringExtra(EXTRA_DVD_URI),
      ::showMenuDialog,
      ::captureFrame,
    )
  }

  /** debug: debug.hakux.state=save:<slot> / load:<slot>, as the menu's (scripted runs). */
  private val stateRequestRunnable = object : Runnable {
    override fun run() {
      nativeTakeStateRequest()?.let { req ->
        val slot = req.substringAfter(':').toIntOrNull()
        if (slot != null && slot in 1..SaveStateStore.SLOTS && nativeStatesAvailable()) {
          when (req.substringBefore(':')) {
            "save" -> saveStates.save(slot)
            "load" -> if (saveStates.state(slot).exists()) saveStates.load(slot)
          }
        }
      }
      fpsHandler.postDelayed(this, STATE_POLL_MS)
    }
  }

  /** The frame on screen, copied from the game's surface (null: it couldn't be). */
  private fun captureFrame(done: (Bitmap?) -> Unit) = copyGameFrame(null, done)

  private fun copyGameFrame(maxWidth: Int?, done: (Bitmap?) -> Unit) {
    val surface = mSurface
    if (surface == null || surface.width <= 0 || surface.height <= 0) {
      done(null)
      return
    }
    val width = maxWidth?.coerceAtMost(surface.width) ?: surface.width
    val height = (surface.height.toLong() * width / surface.width).toInt().coerceAtLeast(1)
    val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      PixelCopy.request(surface, frame, { result ->
        if (result == PixelCopy.SUCCESS) done(frame) else { frame.recycle(); done(null) }
      }, fpsHandler)
    } catch (e: IllegalArgumentException) {
      frame.recycle()
      done(null)
    }
  }

  /** Starts the core again into the savestate at path (SaveStates' Load state). */
  internal fun runningRamMb(): Int = compatibilityStatus()?.ramMb ?: bootRam

  internal fun saveCoreState(path: String): String? = synchronized(stateLock) { nativeSaveState(path) }

  internal fun saveRewindState(path: String): String? = synchronized(stateLock) { nativeSaveRewindState(path) }
  internal fun setRewindAudioBuffer(enabled: Boolean) = nativeSetRewindAudioBuffer(enabled)

  internal fun checkCoreState(path: String): String? = synchronized(stateLock) { nativeStateCheck(path) }

  fun restartInto(path: String, memory: Int? = null, rewindSession: String? = null) {
    if (intent.hasExtra(RoomRun.EXTRA)) {
      android.widget.Toast.makeText(this, R.string.online_room_state_unavailable, android.widget.Toast.LENGTH_LONG).show()
      return
    }
    if (relaunchStarted) return
    relaunchStarted = true
    Log.i(TAG, "savestate: starting the core again into $path")
    val uri = discUri?.toString() ?: intent.getStringExtra(EXTRA_DVD_URI)
    startActivity(
      Intent(this, RelaunchActivity::class.java)
        .putExtra(EXTRA_DVD_URI, uri)
        .putExtra(EXTRA_NETWORK_DISC, intent.getStringExtra(EXTRA_NETWORK_DISC))
        .putExtra(EXTRA_LOADSTATE, path)
        .putExtra(EXTRA_REWIND_SESSION, rewindSession)
        .putExtra(EXTRA_CONTROL_SESSION, controlSession())
        .putExtra(EXTRA_SESSION_TOUCH_PROFILE, sessionTouchProfile?.id)
        .putExtra(EXTRA_SESSION_RAM_REQUESTED, bootRamRequested)
        .putExtra(EXTRA_SESSION_READ_TIMING, bootReadTiming.id)
        .apply { if (memory != null) putExtra(EXTRA_BOOT_RAM, memory) }
        .putExtra(
          LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY,
          intent.getBooleanExtra(LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY, false),
        )
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
      RelaunchActivity.noTransition(this).toBundle(),
    )
    finish()
    RelaunchActivity.noCloseTransition(this)
    android.os.Process.killProcess(android.os.Process.myPid())
  }

  override fun onResume() {
    router?.reloadKeyboard()
    com.rfandango.haku_x.data.UiLanguage.refresh(this)
    super.onResume()
    if (activeRoomRun != null && !initialRoomGuide) fpsHandler.post(waitForRoomGuide)
    experience.reload(gameKey())
    com.rfandango.haku_x.data.CalibrationStore.active(this,gameKey())
    val key = gameKey()
    if (key.isNotBlank()) {
      val settings = GameSettingsProvider.touchSettings(this, key)
      val previousProfile = touchControlProfile
      savedTouchProfile = settings.profile
      racingGyro = settings.racingGyro
      racingSteering = settings.racingSteering
      racingBindings = settings.racingBindings
      onScreenController?.setRacingBindings(racingBindings, TouchControlProfile.usesBurnoutRacingLabels(key))
      onScreenController?.setRacingSteering(racingSteering)
      if (previousProfile != touchControlProfile) applyTouchProfile()
      launchSettings?.let { active ->
        launchSettings = active.copy(values = active.values + mapOf(
          GameSetting.RACING_GYRO.key to racingGyro.toString(),
          GameSetting.RACING_STEERING.key to racingSteering.id,
          GameSetting.RACING_BINDINGS.key to racingBindings.encode(),
        ))
      }
    }
    if (keyboardUsed?.let { !KeyboardPad.isPhysicalKeyboard(InputDevice.getDevice(it)) } == true) {
      keyboardUsed = null
    }
    updateControllerVisibility()
    configureGyroscope()
    activityPaused = false
    syncPause() /* where it stopped (onPause), unless the menu is open */
    handleReplayRequest()
    hideSystemBars()
    val prefs = getSharedPreferences("x1box_prefs", Context.MODE_PRIVATE)
    hudOptions = com.rfandango.haku_x.data.HudPreferences(this).read(prefs.getBoolean("show_fps", true))
    fpsOn = hudOptions.enabled
    applyHudStyle()
    val thermalWarning = experience.options.enabled(com.rfandango.haku_x.data.ExperienceSetting.THERMAL_WARNING)
    if ((fpsOn && hudOptions.temperatures) || thermalWarning) temperatures.start() else temperatures.stop()
    calibration.resume()
    fpsHandler.removeCallbacks(calibrationPrompt)
    if(!calibration.active) fpsHandler.postDelayed(calibrationPrompt,1000)
    if (calibrationRequested) { calibrationRequested=false;fpsHandler.postDelayed({ beginCalibration() },250) }
    hitchesOn = BuildConfig.DEBUG && prefs.getBoolean(PREF_SHOW_HITCHES, false)
    fpsView?.visibility = View.GONE
    if (!hitchesOn) hitchView?.visibility = View.GONE
    fpsHandler.removeCallbacks(fpsRunnable)
    if (showHudMetrics || hitchesOn || thermalWarning) {
      fpsHandler.postDelayed(fpsRunnable, FPS_INTERVAL_MS)
    }
    fpsHandler.removeCallbacks(fatalRunnable)
    if (!fatalShown) {
      fpsHandler.postDelayed(fatalRunnable, FPS_INTERVAL_MS)
    }
    fpsHandler.removeCallbacks(stateRequestRunnable)
    if (BuildConfig.DEBUG) {
      fpsHandler.postDelayed(stateRequestRunnable, STATE_POLL_MS)
    }
    router?.let {
      it.reload()
      fpsHandler.removeCallbacks(rumbleRunnable)
      fpsHandler.postDelayed(rumbleRunnable, RUMBLE_INTERVAL_MS)
    }
  }

  /**
   * The status and navigation bars stay hidden (a swipe shows them for a
   * while). SDL hides them only once its window is fullscreen; started again
   * after a relaunch, the activity got focus before that and the status bar
   * stayed over the top of the game (and the FPS line).
   */
  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) hideSystemBars() else {
      gameRoomVoice?.releaseHold()
      fastForwardOwner = null
      stopLoupe()
      onScreenController?.resetAllInputs()
      router?.releaseMacros()
      router?.releaseKeyboard()
    }
    syncGameSpeed()
    syncGyroscope()
  }

  /** SDL's window style stays full screen: its windowed start showed the status bar for a moment. */
  override fun keepFullscreen() = true

  private fun hideSystemBars() {
    if (Build.VERSION.SDK_INT >= 30) {
      window.insetsController?.let {
        it.hide(WindowInsets.Type.systemBars())
        it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      }
    }
  }

  override fun onPause() {
    fpsHandler.removeCallbacks(waitForRoomGuide)
    hideRoomGuide()
    gameRoomVoice?.stopTalking()
    fpsHandler.removeCallbacks(calibrationPrompt)
    calibration.pause()
    experience.clearKeys { router?.onKey(it) }
    router?.releaseInputs()
    temperatures.stop()
    fpsHandler.removeCallbacks(fpsRunnable)
    fpsHandler.removeCallbacks(fatalRunnable)
    fpsHandler.removeCallbacks(rumbleRunnable)
    router?.stopRumble()
    activityPaused = true
    syncPause() /* the emulation stops (the device suspends, another app in front) */
    experience.stopFastForwardAudio()
    super.onPause()
  }

  override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
    if (requestCode == GameRoomVoice.MIC_PERMISSION) {
      gameRoomVoice?.permissionResult(results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
      return
    }
    super.onRequestPermissionsResult(requestCode, permissions, results)
  }

  override fun onDestroy() {
    fpsHandler.removeCallbacks(waitForRoomGuide)
    hideRoomGuide()
    roomDiagnostics?.dismiss()
    gameRoomVoice?.stopTalking()
    if (roomBound) unbindService(roomControl)
    setFrameDiagnostics(false)
    fpsHandler.removeCallbacks(publishSettings)
    activeSettings.clear()
    menuGameSpeed = 100
    stopFastForward()
    experience.stopFastForwardAudio()
    stopLoupe()
    rewind?.close(keepHistory = relaunchStarted)
    rewind = null
    videoReplay?.close()
    videoReplay = null
    gyroscope?.setActive(false)
    gyroscope = null
    calibration.close()
    temperatures.close()
    fpsHandler.removeCallbacks(fpsRunnable)
    fpsHandler.removeCallbacks(fatalRunnable)
    fpsHandler.removeCallbacks(rumbleRunnable)
    loadingDialog?.dismiss()
    (getSystemService(Context.INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(this)
    multicastLock?.release()
    super.onDestroy()
  }

  /**
   * "Building shaders n / N" in the middle of the start screen while the core
   * builds the game's cached shaders, before the game runs. Polled until the
   * build is over (or 30 s without one).
   */
  private fun setupShaderBuildLine() {
    val line = TextView(this).apply {
      visibility = View.GONE
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
      setShadowLayer(2f, 1f, 1f, Color.BLACK)
      setPadding(24, 12, 24, 12)
      setBackgroundColor(Color.argb(140, 0, 0, 0))
    }
    val params = RelativeLayout.LayoutParams(
      RelativeLayout.LayoutParams.WRAP_CONTENT,
      RelativeLayout.LayoutParams.WRAP_CONTENT,
    ).apply { addRule(RelativeLayout.CENTER_IN_PARENT) }
    mLayout?.addView(line, params)
    val started = SystemClock.uptimeMillis()
    var seen = false
    fpsHandler.post(object : Runnable {
      override fun run() {
        val p = nativeGetShaderBuild()
        val total = p?.getOrNull(1) ?: 0
        val loading = loadingDialog         /* a savestate's load: the progress goes in its dialog */
        if (total > 0) {
          seen = true
          val progress = getString(R.string.shader_build_progress, p!![0], total)
          if (loading != null) {
            loading.say(progress)
          } else {
            line.text = progress
            line.visibility = View.VISIBLE
          }
        } else {
          line.visibility = View.GONE
          loading?.say(null)
          if (seen || SystemClock.uptimeMillis() - started > 30_000) {
            return
          }
        }
        fpsHandler.postDelayed(this, 200)
      }
    })
  }

  /**
   * The title's frame rate and pacing, top left ("show_fps"), and under it,
   * in debug builds, the HLE GPU's stutter and hang monitor ("show_hitches"):
   * counts, the ongoing or last hang and the last stutter, with their causes.
   * Each has its own switch; the monitor takes the top with the FPS off.
   */
  private fun updateHudReadings() {
    val view = fpsView ?: return
    val options = hudOptions
    val reference = experience.options[ExperienceSetting.HUD_REFERENCE_FPS]
    val line = SpannableStringBuilder()

    fun appendMetric(text: String, rating: HudRating? = null) {
      if (text.isEmpty()) return
      if (line.isNotEmpty()) line.append(" | ")
      val start = line.length
      line.append(text)
      if (options.colorMetrics && rating != null) {
        val color = when (rating) {
          HudRating.GOOD -> Color.rgb(118, 236, 139)
          HudRating.FAIR -> Color.rgb(255, 181, 82)
          HudRating.POOR -> Color.rgb(255, 117, 117)
        }
        line.setSpan(ForegroundColorSpan(color), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
    }

    if (options.frameRates) {
      val frames = PresentationMetrics.from(nativeGetPresentationStats(false))
      val guest = frames?.guest?.takeIf { options.guestFps }
      val queued = frames?.queued?.takeIf { options.queuedFps }
      val displayed = frames?.displayed?.takeIf { options.displayedFps }
      guest?.let { appendMetric(getString(R.string.hud_guest_fps, it.fps), HudRating.fps(it.fps, reference)) }
      queued?.let { appendMetric(getString(R.string.hud_queued_fps, it.fps), HudRating.fps(it.fps, reference)) }
      displayed?.let { appendMetric(getString(R.string.hud_displayed_fps, it.fps), HudRating.fps(it.fps, reference)) }
      if (options.hitchMarker && listOfNotNull(guest, queued, displayed).any { it.hasHitch }) line.append(" *")
    }
    if (options.speed) {
      nativeGetFrameStats()?.takeIf { it.size >= 3 }?.let { stats ->
        val speed = EmulationSpeed.read(stats, reference)
        if (speed.paused) appendMetric(getString(R.string.hud_speed_paused))
        else appendMetric(getString(R.string.hud_clock_value, EmulationSpeed.percent(speed.clockPercent)),
          HudRating.speed(speed.clockPercent))
        if (speed.referenceFps > 0) {
          appendMetric(getString(R.string.hud_frame_speed_value,
            EmulationSpeed.percent(speed.framePercent), speed.referenceFps), HudRating.speed(speed.framePercent))
        }
      }
    }
    appendMetric(temperatures.readings.hudText(options.cpu, options.gpu, options.battery))
    view.text = line
    view.visibility = if (line.isNotEmpty()) View.VISIBLE else View.GONE
  }

  private fun applyHudStyle() {
    val fps = fpsView ?: return
    val margin = (4 * resources.displayMetrics.density).toInt()
    fps.maxWidth = (resources.displayMetrics.widthPixels - 2 * margin).coerceAtLeast(1)
    fps.setTextSize(TypedValue.COMPLEX_UNIT_SP, hudOptions.textSize.toFloat())
    fps.ellipsize = android.text.TextUtils.TruncateAt.END
    fps.setBackgroundColor(Color.argb(hudOptions.background * 255 / 100, 0, 0, 0))
    fps.layoutParams = RelativeLayout.LayoutParams(
      RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT,
    ).apply {
      val top = hudOptions.position == com.rfandango.haku_x.data.HudPosition.TOP_LEFT ||
        hudOptions.position == com.rfandango.haku_x.data.HudPosition.TOP_RIGHT
      val left = hudOptions.position == com.rfandango.haku_x.data.HudPosition.TOP_LEFT ||
        hudOptions.position == com.rfandango.haku_x.data.HudPosition.BOTTOM_LEFT
      addRule(if (top) RelativeLayout.ALIGN_PARENT_TOP else RelativeLayout.ALIGN_PARENT_BOTTOM)
      addRule(if (left) RelativeLayout.ALIGN_PARENT_LEFT else RelativeLayout.ALIGN_PARENT_RIGHT)
      setMargins(margin, margin, margin, margin)
    }
  }

  private fun setupFpsOverlay() {
    val fps = TextView(this).apply {
      id = View.generateViewId()
      visibility = View.GONE
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      typeface = Typeface.MONOSPACE
      setShadowLayer(2f, 1f, 1f, Color.BLACK)
      setPadding(16, 8, 16, 8)
      setBackgroundColor(Color.argb(100, 0, 0, 0))
      maxLines = 1
    }
    val params = RelativeLayout.LayoutParams(
      RelativeLayout.LayoutParams.WRAP_CONTENT,
      RelativeLayout.LayoutParams.WRAP_CONTENT,
    ).apply {
      addRule(RelativeLayout.ALIGN_PARENT_TOP)
      addRule(RelativeLayout.ALIGN_PARENT_START)
    }
    mLayout?.addView(fps, params)
    fpsView = fps

    if (!BuildConfig.DEBUG) {
      return
    }
    val hitch = TextView(this).apply {
      text = ""
      visibility = View.GONE
      setTextColor(Color.WHITE)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
      typeface = Typeface.MONOSPACE
      setShadowLayer(2f, 1f, 1f, Color.BLACK)
      setPadding(16, 6, 16, 6)
      setBackgroundColor(Color.argb(100, 0, 0, 0))
      maxLines = 3
    }
    val hitchParams = RelativeLayout.LayoutParams(
      RelativeLayout.LayoutParams.WRAP_CONTENT,
      RelativeLayout.LayoutParams.WRAP_CONTENT,
    ).apply {
      addRule(RelativeLayout.BELOW, fps.id)
      addRule(RelativeLayout.ALIGN_PARENT_START)
      alignWithParent = true            /* the top when the FPS counter is gone */
      topMargin = 4
    }
    mLayout?.addView(hitch, hitchParams)
    hitchView = hitch
  }

  /** The run's cheats in the manifest's order (nativeSetCheat's index), and the game's key; empty: none. */
  @Volatile private var runCheats: List<CheatInfo> = emptyList()
  @Volatile private var runKey = ""

  /** "mods=<manifest>" when the disc's title has mods or cheats (SDL's thread: may extract a mod's files). */
  private fun stagedOnlineM0(): File? {
    if (!BuildConfig.DEBUG || !BuildConfig.ONLINE_M0 ||
      gameKey() != GameOverrides.gameKey(0x4D530064L, 3L, null)) return null
    val root = File(noBackupFilesDir, "online-m0")
    val selector = File(root, "active")
    if (selector.length() != 32L) return null
    val session = runCatching { selector.readText(Charsets.US_ASCII) }.getOrNull()
    if (session?.matches(Regex("[0-9a-f]{32}")) != true) return null
    return File(root, session).takeIf { it.isDirectory }
  }

  private fun modsArg(): String? {
    val source = discUri ?: return null
    val key = gameKey()
    if (!ModCatalog.has(this, key)) return null
    return runCatching { ModRun.write(this, key, source) }
      .onFailure { Log.e(TAG, "mods: ${it.message}") }
      .getOrNull()
      ?.let { (file, cheats) ->
        runKey = key
        runCheats = cheats
        "mods=${file.absolutePath}"
      }
  }

  private val trainers by lazy { XboxTrainers(this, ::nativeTrainerInfo) }
  @Volatile private var trainerRelease: XboxTrainers.Release? = null
  @Volatile private var runTrainers = emptyList<XboxTrainer>()

  private fun trainersArg(): String? {
    val release = networkBoot?.let { XboxTrainers.Release(it.titleId, it.revision, it.regions) } ?: discUri?.let { uri ->
      XboxDisc.open(this, uri) { XboxTrainers.Release(it.titleId, it.version, it.regions) }
    }?.takeIf { it.titleId != 0L } ?: return null
    trainerRelease = release
    return runCatching {
      runTrainers = trainers.list(release)
      if (intent.hasExtra(EXTRA_LOADSTATE) || intent.getBooleanExtra(EXTRA_RELAUNCH, false)) null
      else trainers.argument(release, runTrainers)
    }.onFailure { Log.e(TAG, "Could not prepare Xbox trainers", it) }.getOrNull()
  }

  private fun showCheats() {
    val release = trainerRelease
    val items = mutableListOf<Pair<String, () -> Unit>>()
    if (runCheats.isNotEmpty()) items += getString(R.string.trainer_text_rules) to ::showTextCheats
    for ((label, body) in CheatHints.forGame(this, gameKey())) {
      items += label to {
        showMenuDialog(AlertDialog.Builder(this).setTitle(label).setMessage(body)
          .setPositiveButton(android.R.string.ok, null))
      }
    }
    val builder = AlertDialog.Builder(this)
      .setTitle(R.string.overlay_menu_cheats)
      .setPositiveButton(android.R.string.ok, null)
    if (release != null) {
      builder.setNeutralButton(R.string.trainer_import) { _, _ -> pickTrainer() }
      for (trainer in runTrainers) {
        items += getString(R.string.trainer_file_title, trainer.name, trainer.filename) to {
          showTrainerOptions(release, trainer)
        }
      }
    }
    if (items.isEmpty()) builder.setMessage(R.string.trainer_none)
    else builder.setItems(items.map { it.first }.toTypedArray()) { _, index -> items[index].second() }
    showMenuDialog(builder)
  }

  private fun showTrainerOptions(release: XboxTrainers.Release, trainer: XboxTrainer) {
    val current = trainers.selection(release, trainer)
    val checked = BooleanArray(current.length) { current[it] == '1' }
    val builder = AlertDialog.Builder(this)
      .setTitle(getString(R.string.trainer_options_title, trainer.name))
      .setMultiChoiceItems(trainer.labels.toTypedArray(), checked) { _, index, on -> checked[index] = on }
      .setPositiveButton(R.string.trainer_apply_restart) { _, _ ->
        val message = listOf(trainer.credits.trim(), getString(R.string.trainer_restart_message),
          getString(R.string.game_restart_message)).filter { it.isNotBlank() }.joinToString("\n\n")
        showMenuDialog(AlertDialog.Builder(this)
          .setTitle(R.string.game_restart_title)
          .setMessage(message)
          .setPositiveButton(R.string.game_restart) { _, _ ->
            if (calibration.active || calibration.trial || relaunchStarted) {
              Toast.makeText(this, R.string.game_restart_unavailable, Toast.LENGTH_LONG).show()
            } else if (trainers.save(release, trainer, checked)) {
              restartGame()
            } else {
              Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
            }
          }.setNegativeButton(android.R.string.cancel, null))
      }.setNegativeButton(android.R.string.cancel, null)
    if (trainer.imported != null) {
      builder.setNeutralButton(R.string.common_delete) { _, _ -> confirmTrainerDeletion(release, trainer) }
    }
    showMenuDialog(builder)
  }

  private fun confirmTrainerDeletion(release: XboxTrainers.Release, trainer: XboxTrainer) {
    showMenuDialog(AlertDialog.Builder(this)
      .setTitle(R.string.trainer_delete_title)
      .setMessage(getString(R.string.trainer_delete_message, trainer.filename))
      .setPositiveButton(R.string.common_delete) { _, _ ->
        Thread {
          val result = runCatching { trainers.deleteImported(release, trainer) }
          runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            result.onSuccess {
              runTrainers = runTrainers.filterNot { it.id == trainer.id }
              showCheats()
            }.onFailure { Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
          }
        }.start()
      }.setNegativeButton(android.R.string.cancel, null))
  }

  @Suppress("DEPRECATION")
  private fun pickTrainer() {
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
      .setType("*/*"), PICK_TRAINER)
  }

  @Suppress("DEPRECATION")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode == EXPORT_FRAME_DIAGNOSTICS) {
      finishFrameDiagnosticsExport(resultCode, data)
      return
    }
    if (requestCode != PICK_TRAINER || resultCode != RESULT_OK) return
    val source = data?.data ?: return
    val release = trainerRelease ?: return
    Thread {
      val result = runCatching {
        trainers.importFile(release, source)
        trainers.list(release)
      }
      runOnUiThread {
        if (isFinishing || isDestroyed) return@runOnUiThread
        result.onSuccess {
          runTrainers = it
          showCheats()
        }.onFailure {
          Log.w(TAG, "Cannot import trainer", it)
          Toast.makeText(this, R.string.trainer_invalid, Toast.LENGTH_LONG).show()
        }
      }
    }.start()
  }

  /** Text rules are toggled live at the next vblank. */
  private fun showTextCheats() {
    val cheats = runCheats
    val choices = ModChoices(this, runKey)
    val actions = cheats.map { cheat ->
      val action = when {
        cheat.once -> R.string.cheat_apply_once
        choices.cheat(cheat.name) -> R.string.cheat_disable
        else -> R.string.cheat_enable
      }
      getString(action, cheat.name)
    }
    showMenuDialog(
      AlertDialog.Builder(this)
        .setTitle(R.string.overlay_menu_cheats)
        .setItems(actions.toTypedArray()) { _, i ->
          val cheat = cheats[i]
          if (cheat.once) {
            nativeTriggerCheat(i)
          } else {
            val enabled = !choices.cheat(cheat.name)
            nativeSetCheat(i, enabled)
            choices.setCheat(cheat.name, enabled)
          }
        }
        .setPositiveButton(android.R.string.ok, null)
    )
  }

  /** The game's content URI, opened in this process; the core reads it by descriptor. */
  /** The running game's overrides: by its disc's title ID and version, else its path. */
  private fun gameOverrides(): GameOverrides? = discUri?.let { GameOverrides(this, gameKey()) }

  /**
   * The game's key for its per-game settings and its savestates (the library's
   * too): the disc opened and its XBE read once (it was three times before boot).
   */
  private fun gameKey(): String {
    if (dashboard) return GameOverrides.gameKey(DASHBOARD_TITLE_ID, 0L, null)
    if (NetworkFolders.isNetwork(discUri)) return networkBoot?.key.orEmpty()
    gameKeyMemo?.let { (uri, key) -> if (uri == discUri) return key }
    val (titleId, version) = discUri?.let { uri -> XboxDisc.open(this, uri) {
      reportFullIso = it.partitionOffset != 0L
      it.titleId to it.version
    } } ?: (0L to 0L)
    val path = getSharedPreferences(AppPrefs.NAME, Context.MODE_PRIVATE).getString("current_game_relative_path", null)
    val key = GameOverrides.gameKey(titleId, version, path)
    gameKeyMemo = discUri to key
    return key
  }

  private var gameKeyMemo: Pair<Uri?, String>? = null
  private var reportFullIso: Boolean? = null

  private var discUri: Uri? = null

  /** The dashboard runs (EXTRA_DVD_URI Dashboard.URI, kept by every relaunch): no disc. */
  private var dashboard = false

  /** The disc image's name without its extension (the game's log is named by it). */
  private fun gameName(): String =
    if (dashboard) "Dashboard"
    else discUri?.let { if (NetworkFolders.isNetwork(it)) it.lastPathSegment else DocumentFile.fromSingleUri(this, it)?.name }
      ?.replace(Regex("(\\.xiso)?\\.iso$", RegexOption.IGNORE_CASE), "") ?: "game"

  private fun openDisc(): String {
    val uri = intent.getStringExtra(EXTRA_DVD_URI)
      ?: getSharedPreferences("x1box_prefs", Context.MODE_PRIVATE).getString("dvdUri", null)
    if (uri == Dashboard.URI) {
      dashboard = true
      return "none"
    }
    discUri = uri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
    // SDL asks for its arguments on its own thread. The UI already has the verified disc identity.
    if (NetworkFolders.isNetwork(discUri)) {
      reportFullIso = false
      return ""
    }
    if (uri.isNullOrBlank()) {
      Log.e(TAG, "no game to run")
      return ""
    }
    return try {
      val pfd = com.rfandango.haku_x.data.GameSources.open(this, Uri.parse(uri))
      "fd:${pfd.detachFd()}"
    } catch (e: Exception) {
      Log.e(TAG, "can't open $uri: ${e.message}")
      ""
    }
  }

  private fun openNetwork(uri: Uri): String {
    try {
      val verified = networkBoot ?: throw NetworkImageChanged()
      val fd = NetworkDisc.open(this, uri, verified) { changed ->
        networkFailure = if (changed) R.string.network_disc_changed else R.string.network_disc_read_failed
      }
      return "fd:${fd.detachFd()}"
    } catch (error: Exception) {
      networkFailure = if (error is NetworkImageChanged) R.string.network_disc_changed else R.string.network_disc_unavailable
      return ""
    }
  }

  private val touchLightGun by lazy {
    gameOverrides()?.get(GameSetting.TOUCH_LIGHT_GUN) == "true" && !calibration.trial
  }
  private var savedTouchProfile = TouchControlProfile.CLASSIC
  private var sessionTouchProfile: TouchControlProfile? = null
  private val touchControlProfile get() = sessionTouchProfile ?: savedTouchProfile
  private var racingGyro = false
  private var racingSteering = RacingSteering.WHEEL
  private var racingBindings = RacingBindings.DEFAULT

  private var gunButtons: View? = null
  private var gunPointer = -1
  private val gunLocation = IntArray(2)

  private fun setupLightGunButtons() {
    val buttons = android.widget.LinearLayout(this)
    fun add(label: Int, action: () -> Unit) {
      buttons.addView(android.widget.Button(this).apply {
        setText(label)
        setOnClickListener { action() }
      })
    }
    add(R.string.game_light_gun_reload) { nativeLightGun(GUN_RELOAD, 0f, 0f) }
    add(R.string.game_light_gun_start) { nativeLightGun(GUN_START, 0f, 0f) }
    add(android.R.string.cancel) { nativeLightGun(GUN_BACK, 0f, 0f) }
    add(R.string.game_light_gun_pause) { showMenu() }
    val position = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    position.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
    position.addRule(RelativeLayout.ALIGN_PARENT_END)
    mLayout?.addView(buttons, position)
    gunButtons = buttons
  }

  override fun dispatchTouchEvent(event: MotionEvent): Boolean {
    if (!touchLightGun || !replayPlaying() || !hasWindowFocus()) return super.dispatchTouchEvent(event)
    val surface = mSurface ?: return super.dispatchTouchEvent(event)
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        gunButtons?.takeIf { it.isShown }?.let { row ->
          row.getLocationOnScreen(gunLocation)
          if (event.rawX >= gunLocation[0] && event.rawX < gunLocation[0] + row.width &&
              event.rawY >= gunLocation[1] && event.rawY < gunLocation[1] + row.height) {
            return super.dispatchTouchEvent(event)
          }
        }
        gunPointer = event.getPointerId(0)
      }
      MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
        if (gunPointer == -1) return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.getPointerId(event.actionIndex) == gunPointer) {
          gunPointer = -1
          nativeLightGun(if (event.actionMasked == MotionEvent.ACTION_CANCEL) GUN_CLEAR else GUN_RELEASE, 0f, 0f)
        }
        return true
      }
    }
    val index = event.findPointerIndex(gunPointer)
    if (index < 0) return super.dispatchTouchEvent(event)
    if (surface.width > 0 && surface.height > 0) {
      surface.getLocationInWindow(gunLocation)
      nativeLightGun(GUN_AIM, (event.getX(index) - gunLocation[0]) / surface.width,
        (event.getY(index) - gunLocation[1]) / surface.height)
    }
    return true
  }

  private fun setupOnScreenController() {
    if (touchLightGun) {
      setupLightGunButtons()
      return
    }
    val profile = touchControlProfile
    val overlay = OnScreenController(this, profile = profile, racingSteering = racingSteering).apply {
      setRacingBindings(racingBindings, TouchControlProfile.usesBurnoutRacingLabels(gameKey()))
      layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    if (profile != TouchControlProfile.CLASSIC) Log.i(TAG, "touch profile: ${profile.id}")
    overlay.setControllerListener(overlayBridge)
    overlay.onMenuButtonTapped = { showMenu() }
    overlay.onVisibilityToggleTapped = ::toggleControls
    overlay.onQuickStateTapped = { control ->
      when (control) {
        com.rfandango.haku_x.overlay.ControlId.QUICK_SAVE -> runHotkey(com.rfandango.haku_x.data.HotkeyAction.QUICK_SAVE)
        com.rfandango.haku_x.overlay.ControlId.QUICK_LOAD -> runHotkey(com.rfandango.haku_x.data.HotkeyAction.QUICK_LOAD)
        else -> Unit
      }
    }
    overlay.drawGate = overlayPacer::mayDraw
    val game = gameKey()
    overlay.layoutKey = game // the layout this game has of its own, else the app's
    overlay.onLookSwitched = { on ->
      // the T button: the game's setting follows, as the menu's switch sets it
      runCatching { TouchLookStore.setEnabled(this, game, on) }.onFailure {
        overlay.touchLook = overlay.touchLook.copy(enabled = !on)
        Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
      }
    }
    overlay.touchLook = TouchLookStore.forGame(this, game)
    mLayout?.addView(overlay)
    overlayPacer.attach(overlay)
    onScreenController = overlay
    updateControllerVisibility()
  }

  /**
   * Keep the Light Gun controls available by default even with a gamepad
   * attached. The ordinary controller defaults to shown without a gamepad.
   * An explicit choice lasts for the session.
   */
  private fun onScreenControlsShown() = controlsShown ?: (touchLightGun || (!hasGamepad() && keyboardUsed == null))

  private fun updateControllerVisibility() {
    val shown = onScreenControlsShown()
    gunButtons?.visibility = if (shown) View.VISIBLE else View.GONE
    onScreenController?.visibility = if (calibration.trial) View.GONE else View.VISIBLE
    onScreenController?.minimal = !shown
  }

  private fun toggleControls() {
    controlsShown = !onScreenControlsShown()
    updateControllerVisibility()
    syncGyroscope()
  }

  private fun hasGamepad() = Controllers.connected().isNotEmpty()

  /** The physical controllers to their players (null: the legacy SDL input). */
  private var router: PadRouter? = null
  private val rumbleRunnable = object : Runnable {
    override fun run() {
      router?.pollRumble()
      fpsHandler.postDelayed(this, RUMBLE_INTERVAL_MS)
    }
  }

  private var frameGenerationEnabled = false

  /** The user's choice from the menu; null uses the default for the active controls. */
  private var controlsShown: Boolean? = null
  private var keyboardUsed: Int? = null

  private fun controlSession() = Bundle().apply {
    controlsShown?.let { putBoolean(SESSION_CONTROLS_SHOWN, it) }
    keyboardUsed?.let { putInt(SESSION_KEYBOARD_DEVICE, it) }
  }

  private var editorBar: View? = null

  /**
   * The jewel and the back key open the menu: edit, show or hide the controls,
   * or leave the game. The game stops while it is open; Resume, a tap outside
   * it or back closes it and the game goes on (showMenuDialog).
   */
  private fun showMenu() {
    if(calibration.trial) { calibration.cancel();return }
    if (editorBar != null) return
    val shown = onScreenControlsShown()
    /* savestates: push-buffer mode only (native/state) */
    val states = nativeStatesAvailable()
    val exit = if (launchedExternally) R.string.overlay_menu_exit_frontend else R.string.overlay_menu_exit
    val items = mutableListOf<PauseMenu.Action>()
    fun item(id: PauseActionId, label: Int, run: () -> Unit) {
      items += PauseMenu.Action(id, getString(label), run)
    }
    item(PauseActionId.EXIT, exit) { requestExitGame() }
    item(PauseActionId.RESUME, R.string.overlay_menu_resume) {}
    gameRoomVoice?.takeIf { it.available }?.let { voice ->
      item(PauseActionId.ROOM_VOICE, R.string.room_voice_title, voice::expand)
    }
    activeRoomRun?.let { run ->
      item(PauseActionId.ROOM_GUIDE, if (run.xboxLive) R.string.online_live_guide_title else R.string.online_room_guide_title) {
        showRoomGuide(run)
      }
      if (!run.xboxLive) {
        item(PauseActionId.ROOM_DIAGNOSTICS, R.string.online_diagnostics_title) {
          roomDiagnostics?.dismiss()
          roomDiagnostics = showGameDiagnostics(this, run.directory, roomLaunchAt)
        }
      }
    }
    if (BuildConfig.FRAME_GENERATION_AVAILABLE && !dashboard) {
      val label = if (frameGenerationEnabled) R.string.pause_frame_generation_on
                  else R.string.pause_frame_generation_off
      item(PauseActionId.FRAME_GENERATION, label) {
        frameGenerationEnabled = !frameGenerationEnabled
        nativeSetFrameGeneration(frameGenerationEnabled)
      }
    }
    item(PauseActionId.FAST_FORWARD, R.string.fast_forward_menu, ::showGameSpeed)
    if (!dashboard) {
      item(PauseActionId.TOUCH_CAMERA, R.string.overlay_menu_look, ::showTouchLook)
      if (onScreenController?.hasGameLayout() == true) {
        item(PauseActionId.RESET_GAME_LAYOUT, R.string.overlay_menu_app_layout) {
          if (onScreenController?.resetGameLayout() == true) {
            Toast.makeText(this, R.string.overlay_app_layout_back, Toast.LENGTH_SHORT).show()
          }
        }
      }
    }
    if (states) {
      item(PauseActionId.SAVE, R.string.overlay_menu_save_state) { saveStates.showSlots(save = true) }
      item(PauseActionId.LOAD, R.string.overlay_menu_load_state) { saveStates.showSlots(save = false) }
      item(PauseActionId.REWIND, R.string.rewind_title) {
        rewind?.show() ?: Toast.makeText(this, R.string.rewind_offline_only, Toast.LENGTH_SHORT).show()
      }
    }
    val title = getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE).getString("current_game_title", null)
    fun openGameSettings(section: SettingsCategory) {
      startActivity(Intent(this, LauncherActivity::class.java).apply {
        putExtra(LauncherActivity.EXTRA_SETTINGS_GAME_KEY, gameKey())
        putExtra(LauncherActivity.EXTRA_SETTINGS_GAME_TITLE, title)
        putExtra(LauncherActivity.EXTRA_SETTINGS_GAME_SECTION, section.name)
      })
    }
    item(PauseActionId.SETTINGS, if (dashboard) R.string.ui_pause_settings else R.string.interface_graphics) {
      openGameSettings(SettingsCategory.GRAPHICS)
    }
    if (!dashboard) item(PauseActionId.GAME_CONTROLS, R.string.ui_category_controls) {
      openGameSettings(SettingsCategory.CONTROLS)
    }
    val pins = getSharedPreferences("pause_pins", MODE_PRIVATE).getStringSet("pins", emptySet()).orEmpty()
    val quick = pauseSettings()
    item(PauseActionId.QUICK_SETTINGS, R.string.interface_quick_settings) {}
    item(PauseActionId.FRAME_DIAGNOSTICS, R.string.frame_diag_title, ::showFrameDiagnostics)
    items += quick.map {
      PauseMenu.Action(it.id, it.label, it.open, it.id == PauseActionId.TOUCH_PROFILE || it.key in pins)
    }
    if (!touchLightGun && touchControlProfile == TouchControlProfile.RACING) {
      items += PauseMenu.Action(PauseActionId.RACING_STEERING,
        getString(R.string.game_racing_steering_status, getString(racingSteering.labelRes)), ::showRacingSteering)
      if (GameGyroscope.supported(this)) {
        items += PauseMenu.Action(PauseActionId.RACING_GYRO, getString(R.string.game_racing_gyro_status,
          getString(if (racingGyro) R.string.game_settings_on else R.string.game_settings_off)), ::showRacingGyro)
      }
    }
    val replayEnabled = Build.VERSION.SDK_INT >= 29 && videoReplay?.enabled == true
    if (replayEnabled) item(PauseActionId.SAVE_REPLAY, R.string.replay_save, ::saveVideoReplay)
    item(PauseActionId.RESTART, R.string.game_restart, ::confirmRestartGame)
    item(PauseActionId.EDIT_CONTROLS, R.string.overlay_menu_edit, ::editControls)
    item(PauseActionId.TOGGLE_CONTROLS, if (shown) R.string.overlay_menu_hide else R.string.overlay_menu_show, ::toggleControls)
    item(PauseActionId.PLAYERS, R.string.overlay_menu_controllers, ::showPlayers)
    gyroscope?.takeIf { it.available && it.mode == GyroscopeMode.STEERING }?.let { controller ->
      item(PauseActionId.RECENTER, R.string.game_gyro_recenter, controller::recenter)
    }
    if (nativeGetFrameShown()) item(PauseActionId.PICTURE, R.string.ux_picture_preview, ::showPicturePreview)
    item(PauseActionId.SHADERS, R.string.shader_title, ::showPostShaders)
    if (states) item(PauseActionId.CALIBRATION, R.string.cal_title, ::beginCalibration)
    if (runCheats.isNotEmpty() || trainerRelease != null || CheatHints.forGame(this, gameKey()).isNotEmpty()) {
      item(PauseActionId.CHEATS, R.string.overlay_menu_cheats, ::showCheats)
    }
    item(PauseActionId.SCREENSHOT, R.string.exp_key_screenshot) { experience.screenshot() }
    if (Build.VERSION.SDK_INT >= 29) {
      item(PauseActionId.TOGGLE_REPLAY, if (replayEnabled) R.string.replay_disable else R.string.replay_enable, ::toggleVideoReplay)
    }
    item(PauseActionId.MOVIE_ASPECT, R.string.renderer_movie_toggle) {
      runHotkey(com.rfandango.haku_x.data.HotkeyAction.MOVIE_ASPECT)
    }
    item(PauseActionId.REPORT, R.string.problem_report_title, ::showProblemReport)
    if (!dashboard && CompatibilityWebReport.available) {
      item(PauseActionId.COMPATIBILITY_REPORT, R.string.compatibility_web_report_title, ::showCompatibilityReport)
    }
    val panel = PauseMenu(this, title, items)
    val dialog = showMenuDialog(AlertDialog.Builder(this).setView(panel.view))
    panel.onAction = { action ->
      if (action.id == PauseActionId.QUICK_SETTINGS) showQuickSettings(quick, panel, dialog)
      else {
        action.run()
        dialog.dismiss()
      }
    }
    panel.attach(dialog)
  }

  private fun showRoomGuide(run: RoomRun) {
    val parent = mLayout ?: return
    hideRoomGuide()
    val density = resources.displayMetrics.density
    val padding = (12 * density).toInt()
    val hint = TextView(this).apply {
      setText(when {
        run.xboxLive -> R.string.online_live_guide
        !run.halo2 && run.recommendHosting -> R.string.online_system_link_host
        !run.halo2 -> R.string.online_system_link_guest
        run.recommendHosting -> R.string.online_room_host_guide
        else -> R.string.online_room_guest_guide
      })
      setTextColor(android.graphics.Color.WHITE)
      textSize = 14f
      maxWidth = ((resources.configuration.screenWidthDp - 48).coerceAtLeast(160) * density).toInt()
      setPadding(padding, padding, padding, padding)
      background = android.graphics.drawable.GradientDrawable().apply {
        setColor(0xED222826.toInt())
        cornerRadius = 12 * density
      }
      contentDescription = getString(R.string.online_room_guide_a11y, text)
      setOnClickListener { hideRoomGuide() }
      isFocusable = false
      elevation = 8 * density
    }
    parent.addView(hint, RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT).apply {
      addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
      addRule(RelativeLayout.CENTER_HORIZONTAL)
      bottomMargin = (48 * density).toInt()
    })
    roomGuide = hint
    fpsHandler.postDelayed(dismissRoomGuide, 12_000)
  }

  private fun hideRoomGuide() {
    fpsHandler.removeCallbacks(dismissRoomGuide)
    roomGuide?.let { guide -> (guide.parent as? ViewGroup)?.removeView(guide) }
    roomGuide = null
  }

  private fun setFrameDiagnostics(enabled: Boolean) {
    if (frameDiagnosticsEnabled == enabled) return
    frameDiagnosticsEnabled = enabled
    nativeSetFrameDiagnostics(enabled)
    syncFrameDiagnostics()
  }

  private fun syncFrameDiagnostics() {
    val show = frameDiagnosticsEnabled && nativePaused != true && !fatalShown && !relaunchStarted
    if (!show) {
      fpsHandler.removeCallbacks(frameDiagnosticsPoll)
      frameDiagnosticsGraph?.visibility = View.GONE
      return
    }
    val layout = mLayout ?: return
    val existing = frameDiagnosticsGraph
    if (existing?.visibility == View.VISIBLE) return
    val graph = existing ?: FrameDiagnosticsGraph(this).also {
      frameDiagnosticsGraph = it
      val dm = resources.displayMetrics
      val width = minOf((320 * dm.density).toInt(), dm.widthPixels * 54 / 100)
      val height = (FrameDiagnosticsGraph.heightDp(this) * dm.density).toInt()
      val params = RelativeLayout.LayoutParams(width, height).apply {
        addRule(RelativeLayout.ALIGN_PARENT_TOP)
        addRule(RelativeLayout.ALIGN_PARENT_END)
        topMargin = (36 * dm.density).toInt()
        marginEnd = (8 * dm.density).toInt()
      }
      layout.addView(it, params)
    }
    graph.visibility = View.VISIBLE
    fpsHandler.removeCallbacks(frameDiagnosticsPoll)
    fpsHandler.post(frameDiagnosticsPoll)
  }

  private fun showFrameDiagnostics() {
    val wasEnabled = frameDiagnosticsEnabled
    val snapshot = FrameDiagnostics.from(nativeGetFrameDiagnostics())
    val d = resources.displayMetrics.density
    val panel = android.widget.LinearLayout(this).apply {
      orientation = android.widget.LinearLayout.VERTICAL
      val pad = (18 * d).toInt()
      setPadding(pad, (8 * d).toInt(), pad, (8 * d).toInt())
      addView(android.widget.Switch(this@NativeCoreActivity).apply {
        setText(R.string.frame_diag_live)
        isChecked = frameDiagnosticsEnabled
        setOnCheckedChangeListener { _, checked -> setFrameDiagnostics(checked) }
      }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      addView(FrameDiagnosticsGraph(this@NativeCoreActivity).apply { render(snapshot) },
        ViewGroup.LayoutParams.MATCH_PARENT, (FrameDiagnosticsGraph.heightDp(this@NativeCoreActivity) * d).toInt())
      addView(TextView(this@NativeCoreActivity).apply {
        setText(R.string.frame_diag_private)
        setPadding(0, (8 * d).toInt(), 0, 0)
      }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val body = android.widget.ScrollView(this).apply { addView(panel) }
    val dialog = showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.frame_diag_title).setView(body)
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.frame_diag_export, null))
    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).apply {
      isEnabled = snapshot?.hasSamples == true
      setOnClickListener {
        if (snapshot != null) {
          val metrics = PresentationMetrics.from(nativeGetPresentationStats(true))
          exportFrameDiagnostics(snapshot.export(metrics, wasEnabled))
        }
      }
    }
    dialog.setOnKeyListener { _, key, event ->
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.currentFocus?.performClick()
          true
        }
        KeyEvent.KEYCODE_BUTTON_B -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.dismiss()
          true
        }
        else -> false
      }
    }
  }

  @Suppress("DEPRECATION")
  private fun exportFrameDiagnostics(report: ByteArray) {
    if (pendingFrameDiagnostics != null) return
    pendingFrameDiagnostics = report
    runCatching {
      startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/json").putExtra(Intent.EXTRA_TITLE, "BoxForever-FRAME-DIAGNOSTICS.json"),
        EXPORT_FRAME_DIAGNOSTICS)
    }.onFailure {
      pendingFrameDiagnostics = null
      Toast.makeText(this, R.string.frame_diag_export_failed, Toast.LENGTH_LONG).show()
    }
  }

  private fun finishFrameDiagnosticsExport(resultCode: Int, data: Intent?) {
    val report = pendingFrameDiagnostics
    pendingFrameDiagnostics = null
    if (resultCode != RESULT_OK || report == null) return
    val target = data?.data ?: return
    Thread {
      val saved = runCatching {
        requireNotNull(contentResolver.openOutputStream(target, "wt")).use { it.write(report) }
      }.isSuccess
      runOnUiThread {
        if (!isFinishing && !isDestroyed) {
          Toast.makeText(this, if (saved) R.string.frame_diag_export_saved else R.string.frame_diag_export_failed,
            Toast.LENGTH_LONG).show()
        }
      }
    }.start()
  }

  private fun showGameSpeed() {
    if (xboxNetworkEnabled) {
      Toast.makeText(this, R.string.fast_forward_offline, Toast.LENGTH_SHORT).show()
      return
    }
    val speeds = listOf(100, 150, 200)
    val labels = arrayOf(R.string.fast_forward_100, R.string.fast_forward_150, R.string.fast_forward_200)
      .map { getString(it) }.toTypedArray()
    val selected = speeds.indexOf(menuGameSpeed)
    val dialog = showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.fast_forward_menu)
      .setSingleChoiceItems(labels, selected) { dialog, which ->
        menuGameSpeed = speeds[which]
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null))
    val list = dialog.listView
    list.requestFocus()
    list.setSelection(selected)
    dialog.setOnKeyListener { _, key, event ->
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            if (list.hasFocus()) {
              val choice = list.selectedItemPosition.takeIf { it in speeds.indices } ?: list.checkedItemPosition
              menuGameSpeed = speeds[choice]
              dialog.dismiss()
            } else dialog.currentFocus?.performClick()
          }
          true
        }
        KeyEvent.KEYCODE_BUTTON_B -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.dismiss()
          true
        }
        else -> false
      }
    }
  }

  private data class PauseSetting(val key: String, val id: PauseActionId, val label: String, val open: () -> Unit)

  private fun pauseSettings(): List<PauseSetting> {
    val aspect = launchSettings?.values?.get(GameSetting.ASPECT.key) ?: ASPECT_AUTO
    val nextAspect = GameSettingsProvider.aspect(this, gameKey()) ?: aspect
    val aspectLabel = getString(com.rfandango.haku_x.ui.settings.aspectLabel(aspect))
    val aspectValue = if (aspect == nextAspect) aspectLabel else
      "$aspectLabel · ${getString(R.string.ux_value_next, getString(com.rfandango.haku_x.ui.settings.aspectLabel(nextAspect)))}"
    val session = getString(R.string.interface_session)
    return buildList {
      add(PauseSetting("aspect", PauseActionId.ASPECT, "${getString(R.string.settings_aspect)} · $aspectValue", ::showPauseAspect))
      add(PauseSetting("volume", PauseActionId.VOLUME, "${getString(R.string.exp_volume)} · ${experience.volume}% · $session", ::showPauseVolume))
      val hud = getString(if (fpsOn) R.string.game_settings_on else R.string.game_settings_off)
      add(PauseSetting("hud", PauseActionId.HUD, "${getString(R.string.pause_hud_toggle)} · $hud", ::togglePauseHud))
      if (!touchLightGun && TouchControlProfile.availableForGame(gameKey()).size > 1) {
        val scope = if (sessionTouchProfile != null) " · $session" else ""
        add(PauseSetting("touch", PauseActionId.TOUCH_PROFILE,
          "${getString(R.string.game_touch_profile)} · ${getString(touchControlProfile.labelRes)}$scope", ::showTouchProfiles))
      }
      if (BuildConfig.SLANG_PRESETS && nativeSlangAvailable()) {
        val selected = ExperienceStore(this@NativeCoreActivity).slangPreset(gameKey())
        val value = SlangPresets(this@NativeCoreActivity).find(selected)?.label
          ?: getString(if (SlangPresets.isImported(selected)) R.string.slang_missing else R.string.slang_off)
        add(PauseSetting("slang", PauseActionId.SLANG,
          "${getString(R.string.slang_choose)} · $value", ::showSlangPresets))
      }
    }
  }

  private fun showQuickSettings(options: List<PauseSetting>, panel: PauseMenu, pause: AlertDialog) {
    val dialog = showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.interface_quick_settings)
      .setItems(options.map { it.label }.toTypedArray()) { _, index ->
        options[index].open()
        pause.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(R.string.pause_reorder) { _, _ -> panel.startEdit() })
    dialog.listView.requestFocus()
    dialog.listView.setSelection(0)
    dialog.setOnKeyListener { _, key, event ->
      when (key) {
        KeyEvent.KEYCODE_BUTTON_A -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            val list = dialog.listView
            val selected = list.selectedItemPosition
            if (dialog.currentFocus === list && selected >= 0) {
              list.performItemClick(list.selectedView, selected, list.getItemIdAtPosition(selected))
            } else dialog.currentFocus?.performClick()
          }
          true
        }
        KeyEvent.KEYCODE_BUTTON_B -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.cancel()
          true
        }
        else -> false
      }
    }
  }

  private fun showPauseAspect() {
    val game = gameKey()
    val selected = GameSettingsProvider.aspect(this, game)
    fun finishSelection(dialog: android.content.DialogInterface, saved: Boolean) {
      if (saved) {
        Toast.makeText(this, R.string.settings_applies_next_start, Toast.LENGTH_SHORT).show()
        dialog.dismiss()
        showMenu()
      } else {
        Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
      }
    }
    val dialog = showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.settings_aspect)
      .setSingleChoiceItems(AppPrefs.ASPECTS.map { getString(com.rfandango.haku_x.ui.settings.aspectLabel(it)) }.toTypedArray(),
        AppPrefs.ASPECTS.indexOf(selected)) { choiceDialog, index ->
        finishSelection(choiceDialog, GameSettingsProvider.saveAspect(this, game, AppPrefs.ASPECTS[index]))
      }.setNeutralButton(R.string.settings_enable_xbox_widescreen, null)
      .setNegativeButton(android.R.string.cancel, null))
    dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
      finishSelection(dialog, GameSettingsProvider.enableXboxWidescreen(this, game))
    }
  }

  private fun showPauseVolume() {
    val levels = (0..100 step 5).toList()
    showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.exp_volume)
      .setSingleChoiceItems(levels.map { "$it%" }.toTypedArray(), levels.indexOf(experience.volume)) { dialog, index ->
        experience.setSessionVolume(levels[index])
        dialog.dismiss()
        showMenu()
      }.setNegativeButton(android.R.string.cancel, null))
  }

  private fun togglePauseHud() {
    val store = com.rfandango.haku_x.data.HudPreferences(this)
    val saved = store.read(fpsOn)
    val next = saved.copy(enabled = !saved.enabled)
    runCatching { store.write(next) }.onSuccess {
      hudOptions = next
      fpsOn = next.enabled
      applyHudStyle()
      fpsView?.visibility = View.GONE
      val thermalWarning = experience.options.enabled(com.rfandango.haku_x.data.ExperienceSetting.THERMAL_WARNING)
      if ((fpsOn && hudOptions.temperatures) || thermalWarning) temperatures.start() else temperatures.stop()
      fpsHandler.removeCallbacks(fpsRunnable)
      if (showHudMetrics || hitchesOn || thermalWarning) fpsHandler.post(fpsRunnable)
    }.onFailure {
      Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
    }
    showMenu()
  }

  private fun showTouchProfiles() {
    val key = gameKey()
    val options = TouchControlProfile.availableForGame(key)
    var pending = touchControlProfile
    val dialog = showMenuDialog(AlertDialog.Builder(this)
      .setTitle(R.string.game_touch_profile)
      .setSingleChoiceItems(options.map { getString(it.labelRes) }.toTypedArray(), options.indexOf(pending)) { _, which ->
        pending = options[which]
      }
      .setNegativeButton(R.string.game_touch_use_this_session, null)
      .setPositiveButton(R.string.game_touch_remember_for_game, null)
      .setNeutralButton(android.R.string.cancel, null))
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
      sessionTouchProfile = pending
      applyTouchProfile()
      dialog.dismiss()
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
      if (GameSettingsProvider.saveTouchProfile(this, key, pending)) {
        savedTouchProfile = pending
        sessionTouchProfile = null
        applyTouchProfile()
        dialog.dismiss()
      } else {
        Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
      }
    }
    dialog.setOnKeyListener { _, keyCode, event ->
      when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            val list = dialog.listView
            val index = list.selectedItemPosition
            if (dialog.currentFocus === list && index >= 0) {
              list.performItemClick(list.selectedView, index, list.getItemIdAtPosition(index))
            } else {
              dialog.currentFocus?.performClick()
            }
          }
          true
        }
        KeyEvent.KEYCODE_BUTTON_B -> {
          if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dialog.cancel()
          true
        }
        else -> false
      }
    }
  }

  private fun applyTouchProfile() {
    val profile = touchControlProfile
    onScreenController?.setTouchProfile(profile)
    configureGyroscope()
    syncGyroscope()
    launchSettings?.let { active ->
      launchSettings = active.copy(values = active.values + (GameSetting.TOUCH_PROFILE.key to profile.id))
      publishSettings.run()
    }
    Log.i(TAG, "touch profile: ${profile.id} (${if (sessionTouchProfile != null) "session" else "saved"})")
  }

  private fun showRacingGyro() {
    val choices = listOf(R.string.game_settings_off, R.string.game_settings_on).map(::getString).toTypedArray()
    showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.game_racing_gyro)
      .setSingleChoiceItems(choices, if (racingGyro) 1 else 0) { dialog, which ->
        val enabled = which == 1
        if (GameSettingsProvider.saveRacingGyro(this, gameKey(), enabled)) {
          racingGyro = enabled
          configureGyroscope()
          launchSettings?.let { active ->
            launchSettings = active.copy(values = active.values + (GameSetting.RACING_GYRO.key to enabled.toString()))
            publishSettings.run()
          }
          Log.i(TAG, "racing gyroscope: ${if (enabled) "on" else "off"}")
          dialog.dismiss()
        } else {
          Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
        }
      }.setNegativeButton(android.R.string.cancel, null))
  }

  private fun showRacingSteering() {
    val choices = RacingSteering.entries
    showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.game_racing_steering)
      .setSingleChoiceItems(choices.map { getString(it.labelRes) }.toTypedArray(), choices.indexOf(racingSteering)) { dialog, which ->
        val mode = choices[which]
        if (GameSettingsProvider.saveRacingSteering(this, gameKey(), mode)) {
          racingSteering = mode
          onScreenController?.setRacingSteering(mode)
          launchSettings?.let { active ->
            launchSettings = active.copy(values = active.values + (GameSetting.RACING_STEERING.key to mode.id))
            publishSettings.run()
          }
          Log.i(TAG, "racing steering: ${mode.id}")
          dialog.dismiss()
        } else {
          Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show()
        }
      }.setNegativeButton(android.R.string.cancel, null))
  }

  private fun rememberCompatibilityReport(metrics: Boolean) {
    val prefs = getSharedPreferences(AppPrefs.NAME, MODE_PRIVATE)
    val name = prefs.getString("current_game_title", null) ?: gameName()
    val settings = launchSettings?.values.orEmpty() + mapOf("ram_requested" to bootRamRequested,
      "ram_source" to bootRamSource, "read_timing_requested" to bootReadTiming.id)
    val path = prefs.getString("current_game_relative_path", null)
    val format = when (path?.substringAfterLast('.')?.lowercase(java.util.Locale.ROOT)) {
      "cci" -> "CCI"
      "cso" -> "CSO"
      "chd" -> "CHD"
      "iso", "xiso" -> if (reportFullIso == true) "ISO" else "XISO"
      "xbe" -> "Folder"
      else -> null
    }
    AutomaticCompatibilityReport.remember(this, AutomaticCompatibilityReport.Sample(
      gameKey(), name, compatibilitySession, (SystemClock.elapsedRealtime() - compatibilityStarted) / 1000,
      compatibilityStatus(), settings, if (metrics) nativeGetPresentationStats(false) else null,
      if (metrics) nativeGetProblemStats() else null, if (metrics) nativeGetFrameStats() else null,
      when {
        intent.hasExtra(EXTRA_LOADSTATE) -> "emulator_state"
        intent.getBooleanExtra(EXTRA_RELAUNCH, false) -> "guest_relaunch"
        else -> "cold"
      }, format, nativePostShaderStatus(), nativeSlangStatus()))
    hasCompatibilitySample = true
  }

  private fun showCompatibilityReport(fatalKind: Int? = null) {
    if (!hasCompatibilitySample) rememberCompatibilityReport(false)
    val key = gameKey()
    val uri = discUri
    val waiting = showMenuDialog(AlertDialog.Builder(this).setMessage(R.string.problem_report_preparing).setCancelable(false))
    Thread({
      val hash = AutomaticCompatibilityReport.fingerprint(applicationContext, uri)
      AutomaticCompatibilityReport.prepareConfirmation(this, key, fatalKind, hash) { builder ->
        if (!isFinishing && !isDestroyed) {
          showMenuDialog(builder)
          waiting.dismiss()
        }
      }
    }, "CompatibilityReportIdentity").start()
  }

  private fun showProblemReport() {
    val key = gameKey()
    val uri = discUri
    val fullIso = reportFullIso
    val values = launchSettings?.values
    val metrics = ProblemReport.Metrics.from(nativeGetProblemStats(), nativeGetPresentationStats(true))
    val waiting = showMenuDialog(AlertDialog.Builder(this).setMessage(R.string.problem_report_preparing).setCancelable(false))
    Thread {
      val prepared = runCatching {
        val media = uri?.let { com.rfandango.haku_x.data.GameSources.metadata(this, it) }
        val name = media?.first?.takeUnless(NetworkFolders::isNetwork)?.let { DocumentFile.fromSingleUri(this, it)?.name }
        val format = when {
          dashboard -> "Dashboard"
          NetworkFolders.isNetwork(uri) -> "Network XISO"
          else -> ProblemReport.format(name, media?.second == true, fullIso)
        }
        ProblemReport.create(applicationContext, ProblemReport.Run(key, format,
          values?.get(GameSetting.RENDER_SCALE.key), values?.get(GameSetting.RAM_MB.key)?.toIntOrNull(), metrics))
      }
      runOnUiThread {
        if (!isFinishing && !isDestroyed) {
          prepared.onSuccess { showMenuDialog(ProblemReport.preview(this, it)) }
            .onFailure { ProblemReport.failure(this) }
          waiting.dismiss()
        }
      }
    }.start()
  }

  private fun showPicturePreview() {
    if (discUri == null) return
    val game = gameKey()
    val startup = launchSettings ?: return
    val controls = com.rfandango.haku_x.data.PictureControl.entries
    val current = controls.map { startup.values[it.setting.key]?.toIntOrNull() ?: 100 }.toIntArray()
    com.rfandango.haku_x.ui.PicturePreview(this, current, ::nativeSetPicture) { contrast, gamma ->
      if (!com.rfandango.haku_x.data.GameSettingsProvider.savePicture(this, game, contrast, gamma)) {
        return@PicturePreview false
      }
      launchSettings = startup.copy(values = startup.values +
        mapOf(GameSetting.CONTRAST.key to contrast.toString(), GameSetting.GAMMA.key to gamma.toString()))
      publishSettings.run()
      true
    }.show { builder, cleanup -> showMenuDialog(builder, cleanup) }
  }

  private fun showPostShaders() {
    val store = ExperienceStore(this)
    val game = gameKey()
    val imported = if (BuildConfig.SLANG_PRESETS && nativeSlangAvailable()) SlangPresets(this) else null
    val preset = imported?.find(store.slangPreset(game))
    val options = store.effective(game)
    val slangStatus = when (nativeSlangStatus()) {
      2 -> R.string.slang_status_active
      3 -> R.string.slang_status_failed
      else -> R.string.shader_runtime_pending
    }
    val builtInStatus = when (nativePostShaderStatus()) {
      1 -> R.string.shader_runtime_active
      2 -> R.string.shader_runtime_fallback
      else -> R.string.shader_runtime_pending
    }
    val status = when {
      preset == null -> getString(builtInStatus)
      options[ExperienceSetting.POST_SHADER] == PostShaders.VHS ->
        listOf(slangStatus, builtInStatus).distinct().joinToString("\n") { getString(it) }
      else -> getString(slangStatus)
    }
    val panel = com.rfandango.haku_x.ui.settings.PostShaderPanel(
      this, options, store.effective(), status, ::nativeSetPostShaderControls,
      imported?.let {
        (preset?.label ?: getString(R.string.slang_title)) to ::showSlangPresets
      },
    )
    val dialog = showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.shader_title)
      .setView(panel.view)
      .setPositiveButton(R.string.shader_apply) { _, _ ->
        runCatching { store.setAll(panel.changes, game) }
          .onFailure { Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
      }.setNegativeButton(android.R.string.cancel, null)) {
      nativeSetPostShaderControls(PostShaders.controls(store.effective(game)))
    }
    dialog.window?.apply {
      clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
      if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
        val metrics = resources.displayMetrics
        val width = minOf((360 * metrics.density).toInt(), metrics.widthPixels * 2 / 5)
        setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
        setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
      }
    }
  }

  private fun showSlangPresets() {
    val store = ExperienceStore(this)
    val library = SlangPresets(this)
    val game = gameKey()
    Thread {
      val selection = store.ownSlangPreset(game)
      val loaded = runCatching { library.installed(store.slangPreset(game)) }
      runOnUiThread {
        if (isFinishing || isDestroyed) return@runOnUiThread
        val presets = loaded.getOrElse {
          Toast.makeText(this, R.string.slang_library_unavailable, Toast.LENGTH_LONG).show()
          emptyList()
        }
        val entries = listOf(null to getString(R.string.extra_picture_use_global_value),
          SlangPresets.BUILTIN to getString(R.string.slang_off)) + presets.map { it.id to it.label }
        val current = entries.indexOfFirst { it.first == selection }
        showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.slang_title)
          .setSingleChoiceItems(entries.map { it.second }.toTypedArray(), current) { dialog, index ->
            runCatching {
              library.select(store, game, entries[index].first)
              nativeSetSlangPreset(library.find(store.slangPreset(game))?.file?.path)
            }.onFailure { Toast.makeText(this, R.string.extra_save_failed, Toast.LENGTH_LONG).show() }
            dialog.dismiss()
          }.setNegativeButton(android.R.string.cancel, null))
      }
    }.start()
  }

  private fun confirmRestartGame() {
    if (calibration.active || calibration.trial || relaunchStarted) {
      Toast.makeText(this, R.string.game_restart_unavailable, Toast.LENGTH_LONG).show()
      return
    }
    showMenuDialog(AlertDialog.Builder(this)
      .setTitle(R.string.game_restart_title)
      .setMessage(R.string.game_restart_message)
      .setPositiveButton(R.string.game_restart) { _, _ -> restartGame() }
      .setNegativeButton(android.R.string.cancel, null))
  }

  /** The players the core has a controller plugged in for (bit n: player n + 1). */
  private var plugged = 1

  /**
   * The players' controllers plugged in and pulled out as the connected ones
   * and the controller settings change: player 1 and each player a
   * connected controller plays as (the router's assignment).
   */
  private fun syncPads() {
    val r = router ?: return
    var mask = 1
    for (p in r.assignment.values) mask = mask or (1 shl p)
    if (mask != plugged) {
      plugged = mask
      nativeSetPads(mask)
    }
  }

  /**
   * The menu's Controllers: which controller plays as which player, changed
   * at once (and kept, as the settings' Players), its controller plugged in
   * or pulled out at once as well.
   */
  private fun showPlayers() {
    val r = router ?: return
    val config = Controllers.load(this)
    val devices = Controllers.connected()
    val byId = devices.associateBy { it.id }
    val names = (0 until Controllers.PLAYERS).map { p ->
      val s = config.slots[p]
      val dev = r.assignment.entries.firstOrNull { it.value == p }?.let { byId[it.key]?.name }
      val what = when (s.mode) {
        PlayerSlot.OFF -> getString(R.string.controllers_off)
        PlayerSlot.DEVICE -> dev ?: getString(R.string.controllers_not_connected, s.name)
        else -> dev?.let { getString(R.string.controllers_auto_is, it) } ?: getString(R.string.controllers_auto)
      }
      getString(R.string.controllers_player, p + 1) + ": " + what
    }
    showMenuDialog(
      AlertDialog.Builder(this)
        .setTitle(R.string.overlay_menu_controllers)
        .setItems(names.toTypedArray()) { _, p -> pickController(p, config, devices) }
        .setNegativeButton(android.R.string.cancel, null)
    )
  }

  private fun pickController(player: Int, config: Controllers.Config, devices: List<InputDevice>) {
    val options = mutableListOf(PlayerSlot() to getString(R.string.controllers_auto))
    for (d in devices) options += PlayerSlot(PlayerSlot.DEVICE, Controllers.unitKey(d), d.name ?: "") to (d.name ?: "?")
    if (player > 0) options += PlayerSlot(PlayerSlot.OFF) to getString(R.string.controllers_off)
    showMenuDialog(AlertDialog.Builder(this)
      .setTitle(getString(R.string.controllers_player, player + 1))
      .setItems(options.map { it.second }.toTypedArray()) { _, i ->
        val slot = options[i].first
        /* a controller chosen for this player leaves any other it played as */
        val slots = config.slots.mapIndexed { p, s ->
          when {
            p == player -> slot
            slot.mode == PlayerSlot.DEVICE && s.mode == PlayerSlot.DEVICE && s.key == slot.key -> PlayerSlot()
            else -> s
          }
        }
        val next = config.copy(slots = slots)
        Controllers.save(this, next)
        router?.reload()
        syncPads()
      }
      .setNegativeButton(android.R.string.cancel, null))
  }

  /**
   * The menu's Touch camera: swipe to look and how it feels, for this game,
   * changed at once and kept. The game stays stopped while it is open, so a
   * change is tried by resuming.
   */
  private fun showTouchLook() {
    val key = gameKey()
    val c = TouchLookStore.forGame(this, key)
    fun percent(v: Int) = "$v%"
    fun vertical(v: Int) = if (v == TouchLookConfig.SAME) getString(R.string.look_vertical_same) else percent(v)
    val items = mutableListOf<Pair<String, () -> Unit>>(
      getString(R.string.settings_look_enable) + ": " + onOff(c.enabled) to {
        setTouchLook(key, c.copy(enabled = !c.enabled))
        showTouchLook()
      },
      getString(R.string.settings_look_sensitivity) + ": " + percent(c.sensitivity) to {
        pickTouchLook(key, R.string.settings_look_sensitivity, TouchLookConfig.SENSITIVITIES, c.sensitivity, ::percent) {
          c.copy(sensitivity = it)
        }
      },
      getString(R.string.settings_look_vertical) + ": " + vertical(c.sensitivityY) to {
        pickTouchLook(key, R.string.settings_look_vertical, TouchLookConfig.VERTICALS, c.sensitivityY, ::vertical) {
          c.copy(sensitivityY = it)
        }
      },
      getString(R.string.settings_look_deadzone) + ": " + percent(c.deadZone) to {
        pickTouchLook(key, R.string.settings_look_deadzone, TouchLookConfig.DEAD_ZONES, c.deadZone, ::percent) {
          c.copy(deadZone = it)
        }
      },
      getString(R.string.settings_look_accel) + ": " + getString(TouchLookConfig.accelLabel(c.accel)) to {
        pickTouchLook(
          key, R.string.settings_look_accel, TouchLookConfig.ACCELS, c.accel,
          { getString(TouchLookConfig.accelLabel(it)) },
        ) { c.copy(accel = it) }
      },
      getString(R.string.settings_look_smoothing) + ": " + getString(TouchLookConfig.smoothingLabel(c.smoothing)) to {
        pickTouchLook(
          key, R.string.settings_look_smoothing, TouchLookConfig.SMOOTHINGS, c.smoothing,
          { getString(TouchLookConfig.smoothingLabel(it)) },
        ) { c.copy(smoothing = it) }
      },
      getString(R.string.settings_look_area) + ": " + getString(TouchLookConfig.areaLabel(c.area)) to {
        pickTouchLook(
          key, R.string.settings_look_area, TouchLookConfig.AREAS, c.area,
          { getString(TouchLookConfig.areaLabel(it)) },
        ) { c.copy(area = it, dynamicStick = c.dynamicStick && it != TouchLookConfig.AREA_ALL) }
      },
      getString(R.string.settings_look_invert_x) + ": " + onOff(c.invertX) to {
        setTouchLook(key, c.copy(invertX = !c.invertX))
        showTouchLook()
      },
      getString(R.string.settings_look_invert_y) + ": " + onOff(c.invertY) to {
        setTouchLook(key, c.copy(invertY = !c.invertY))
        showTouchLook()
      },
      getString(R.string.settings_look_dynamic) + ": " + onOff(c.dynamicStick) to {
        if (!c.dynamicStick && c.area == TouchLookConfig.AREA_ALL) {
          Toast.makeText(this, R.string.look_dynamic_needs_right, Toast.LENGTH_LONG).show()
        } else {
          setTouchLook(key, c.copy(dynamicStick = !c.dynamicStick))
        }
        showTouchLook()
      },
      getString(R.string.look_menu_buttons) + "\u2026" to ::showLookButtons,
      getString(R.string.look_menu_taps) + "\u2026" to ::showLookTaps,
      getString(R.string.look_menu_turbo) + "\u2026" to ::showLookTurbo,
    )
    if (TouchLookStore.hasOwn(this, key)) {
      items += getString(R.string.look_menu_use_app) to {
        setTouchLook(key, null)
        showTouchLook()
      }
    }
    showMenuDialog(
      AlertDialog.Builder(this)
        .setTitle(R.string.look_menu_title)
        .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
        .setPositiveButton(android.R.string.ok, null)
    )
  }

  private fun onOff(on: Boolean) = getString(if (on) R.string.game_settings_on else R.string.game_settings_off)

  /** What a source is called: a custom button, or a double tap on a half of the screen. */
  private fun sourceName(source: Int): String = when (source) {
    TouchLookConfig.TAP_LEFT -> getString(R.string.look_tap_left)
    TouchLookConfig.TAP_RIGHT -> getString(R.string.look_tap_right)
    else -> getString(R.string.look_button_n, source)
  }

  /** The pad buttons a source presses, as text ("A + R", or None). */
  private fun mappingText(c: TouchLookConfig, source: Int): String {
    val targets = c.targets(source)
    if (targets.isEmpty()) return getString(R.string.look_target_none)
    return targets.joinToString(" + ") { getString(TouchLookConfig.targetLabel(it)) }
  }

  /** A submenu of the Touch camera: its rows, and Back to the Touch camera (which opens before this closes). */
  private fun showLookList(title: Int, items: List<Pair<String, () -> Unit>>) {
    showMenuDialog(
      AlertDialog.Builder(this)
        .setTitle(title)
        .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
        .setPositiveButton(R.string.look_menu_back) { _, _ -> showTouchLook() }
    )
  }

  /** The custom buttons 0, 1 and 2: what each presses. */
  private fun showLookButtons() {
    val key = gameKey()
    val c = TouchLookStore.forGame(this, key)
    val items = (TouchLookConfig.BUTTON_0..TouchLookConfig.BUTTON_2).map { i ->
      sourceName(i) + ": " + mappingText(c, i) to {
        pickTouchMapping(key, i) { showLookButtons() }
      }
    }
    showLookList(R.string.look_menu_buttons, items)
  }

  /** The double taps (a tap and a quick second one that is held), and how quick that is. */
  private fun showLookTaps() {
    val key = gameKey()
    val c = TouchLookStore.forGame(this, key)
    val items = listOf<Pair<String, () -> Unit>>(
      sourceName(TouchLookConfig.TAP_LEFT) + ": " + mappingText(c, TouchLookConfig.TAP_LEFT) to {
        pickTouchMapping(key, TouchLookConfig.TAP_LEFT) { showLookTaps() }
      },
      sourceName(TouchLookConfig.TAP_RIGHT) + ": " + mappingText(c, TouchLookConfig.TAP_RIGHT) to {
        pickTouchMapping(key, TouchLookConfig.TAP_RIGHT) { showLookTaps() }
      },
      getString(R.string.settings_look_tap_gap) + ": " + c.tapMs + " ms" to {
        pickTouchLook(
          key, R.string.settings_look_tap_gap, TouchLookConfig.TAP_GAPS, c.tapMs,
          { "$it ms" },
          then = { showLookTaps() },
        ) { c.copy(tapMs = it) }
      },
    )
    showLookList(R.string.look_menu_taps, items)
  }

  /** Which sources press over and over while held, and how fast. */
  private fun showLookTurbo() {
    val key = gameKey()
    val c = TouchLookStore.forGame(this, key)
    val items = mutableListOf<Pair<String, () -> Unit>>()
    for (i in 0 until TouchLookConfig.SOURCES) {
      items += sourceName(i) + ": " + onOff(c.hasTurbo(i)) to {
        setTouchLook(key, c.withTurbo(i, !c.hasTurbo(i)))
        showLookTurbo()
      }
    }
    items += getString(R.string.settings_look_turbo_rate) + ": " + c.turboMs + " ms" to {
      pickTouchLook(
        key, R.string.settings_look_turbo_rate, TouchLookConfig.TURBO_PERIODS, c.turboMs,
        { "$it ms" },
        then = { showLookTurbo() },
      ) { c.copy(turboMs = it) }
    }
    showLookList(R.string.look_menu_turbo, items)
  }

  /**
   * What a source presses: the first button, then a second (or none), each picked from the pad's buttons.
   * The next dialog opens before the one chosen from closes, so the game stays stopped.
   */
  private fun pickTouchMapping(key: String, source: Int, then: () -> Unit) {
    val names = listOf("") + TouchLookConfig.TARGETS
    fun label(name: String) =
      if (name.isEmpty()) getString(R.string.look_target_none) else getString(TouchLookConfig.targetLabel(name))
    fun ask(title: Int, picked: (String) -> Unit) {
      showMenuDialog(
        AlertDialog.Builder(this)
          .setTitle(getString(title, sourceName(source)))
          .setSingleChoiceItems(names.map(::label).toTypedArray(), -1) { dialog, which ->
            picked(names[which])
            dialog.dismiss()
          }
          .setNegativeButton(android.R.string.cancel) { _, _ -> then() }
      )
    }
    ask(R.string.look_pick_first) { first ->
      ask(R.string.look_pick_second) { second ->
        val c = TouchLookStore.forGame(this, key)
        setTouchLook(key, c.withTargets(source, listOf(first, second)))
        then()
      }
    }
  }

  /**
   * One Touch camera value chosen from a list: applied at once, then back (to the Touch camera, or to
   * the submenu it was chosen in). That opens before this closes, so the game stays stopped (a
   * single-choice dialog stays open till it is dismissed).
   */
  private fun pickTouchLook(
    key: String,
    title: Int,
    values: List<Int>,
    current: Int,
    label: (Int) -> String,
    then: () -> Unit = { showTouchLook() },
    apply: (Int) -> TouchLookConfig,
  ) {
    showMenuDialog(
      AlertDialog.Builder(this)
        .setTitle(title)
        .setSingleChoiceItems(values.map(label).toTypedArray(), values.indexOf(current)) { dialog, which ->
          setTouchLook(key, apply(values[which]))
          then()
          dialog.dismiss()
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> then() }
    )
  }

  /** This game's Touch camera settings, kept and in use at once; null: the app's again. */
  private fun setTouchLook(key: String, config: TouchLookConfig?) {
    TouchLookStore.setGame(this, key, config)
    onScreenController?.touchLook = TouchLookStore.forGame(this, key)
  }

  /** The layout editor over the running game (input to the game pauses meanwhile). */
  private fun editControls() {
    val overlay = onScreenController ?: return
    Toast.makeText(this, R.string.overlay_edit_game_note, Toast.LENGTH_LONG).show()
    overlay.minimal = false
    overlay.editing = true
    val bar = OverlayEditorBar(this, overlay) { closeEditor() }
    val params = RelativeLayout.LayoutParams(
      RelativeLayout.LayoutParams.WRAP_CONTENT,
      RelativeLayout.LayoutParams.WRAP_CONTENT,
    ).apply {
      addRule(RelativeLayout.ALIGN_PARENT_TOP)
      addRule(RelativeLayout.CENTER_HORIZONTAL)
    }
    mLayout?.addView(bar, params)
    editorBar = bar
    syncPause()
  }

  /** A frontend (ES-DE...) launched the game: there's no library to go back to. */
  private val launchedExternally
    get() = intent.getBooleanExtra(LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY, false)

  /**
   * The game closes: back to the frontend that launched it (Android shows
   * what was under the game, its own task or this one), or to the library.
   * The core keeps its state in this process for one run, so the process
   * goes with the game.
   */
  private fun requestExitGame(destination: ExitDestination = defaultExitDestination()) {
    if (exitSaving) return
    val options = com.rfandango.haku_x.data.ExperienceStore(this).effective(gameKey())
    if (!fatalShown && nativeStatesAvailable() && nativeGetFrameShown() && options.enabled(com.rfandango.haku_x.data.ExperienceSetting.AUTO_SAVE)) {
      exitSaving = true
      saveStates.save(SaveStateStore.AUTO_SLOT) { saved ->
        if (saved) exitGame(destination) else {
          exitSaving = false
          showMenuDialog(AlertDialog.Builder(this).setTitle(R.string.state_save_failed_title)
            .setMessage(R.string.exp_auto_failed)
            .setPositiveButton(R.string.exp_exit_without_save) { _, _ -> exitGame(destination) }
            .setNegativeButton(android.R.string.cancel, null))
        }
      }
    } else exitGame(destination)
  }

  private fun runHotkey(action: com.rfandango.haku_x.data.HotkeyAction) {
    when (action) {
      com.rfandango.haku_x.data.HotkeyAction.MENU -> showMenu()
      com.rfandango.haku_x.data.HotkeyAction.SCREENSHOT -> experience.screenshot()
      com.rfandango.haku_x.data.HotkeyAction.SAVE_VIDEO_REPLAY -> saveVideoReplay()
      com.rfandango.haku_x.data.HotkeyAction.LOUPE,
      com.rfandango.haku_x.data.HotkeyAction.REWIND_FORWARD -> Unit // handled on both key edges
      com.rfandango.haku_x.data.HotkeyAction.REWIND_BACK -> {
        rewind?.show(back = true) ?: Toast.makeText(this, R.string.rewind_offline_only, Toast.LENGTH_SHORT).show()
      }
      com.rfandango.haku_x.data.HotkeyAction.QUICK_SAVE -> if (nativeStatesAvailable()) saveStates.save(SaveStateStore.QUICK_SLOT)
      com.rfandango.haku_x.data.HotkeyAction.QUICK_LOAD -> if (nativeStatesAvailable()) {
        if (saveStates.state(SaveStateStore.QUICK_SLOT).isFile) saveStates.load(SaveStateStore.QUICK_SLOT)
        else Toast.makeText(this, R.string.exp_quick_empty, Toast.LENGTH_SHORT).show()
      }
      com.rfandango.haku_x.data.HotkeyAction.EXIT_LIBRARY -> requestExitGame(ExitDestination.LIBRARY)
      com.rfandango.haku_x.data.HotkeyAction.EXIT_APP -> requestExitGame(ExitDestination.APP)
      com.rfandango.haku_x.data.HotkeyAction.SAVE_MENU -> if (nativeStatesAvailable()) saveStates.showSlots(save = true)
      com.rfandango.haku_x.data.HotkeyAction.LOAD_MENU -> if (nativeStatesAvailable()) saveStates.showSlots(save = false)
      com.rfandango.haku_x.data.HotkeyAction.MOVIE_ASPECT -> Toast.makeText(this,
        if(nativeToggleMovie()) R.string.renderer_movie_on else R.string.renderer_movie_off,Toast.LENGTH_SHORT).show()
    }
  }

  private enum class ExitDestination { LIBRARY, APP, FRONTEND }

  private fun defaultExitDestination() =
    if (launchedExternally) ExitDestination.FRONTEND else ExitDestination.LIBRARY

  private fun exitGame(destination: ExitDestination = defaultExitDestination()) {
    com.rfandango.haku_x.data.CloudGameDataJob.schedule(this)
    when (destination) {
      ExitDestination.LIBRARY -> {
        startActivity(
          Intent(this, LauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .apply {
              if (!launchedExternally && !dashboard) {
                putExtra(LauncherActivity.EXTRA_RETURN_GAME, AppPrefs(this@NativeCoreActivity).lastGameUri?.toString())
              }
            }
        )
        finish()
      }
      ExitDestination.APP -> finishAndRemoveTask()
      ExitDestination.FRONTEND -> finish()
    }
    android.os.Process.killProcess(android.os.Process.myPid())
  }

  /**
   * The same disc again in a new core process, booting the XBE the title
   * launched (the core saved its launch data page). RelaunchActivity, in the
   * main process, starts it once this process is gone, showing the frame on
   * screen now (copied from the surface) until the new core shows its own.
   */
  private var relaunching = false

  private fun relaunchCore() {
    if (relaunching) return
    relaunching = true
    Log.i(TAG, "relaunch: the title launched another XBE; starting the core again")
    val surface = mSurface
    if (surface != null && surface.width > 0 && surface.height > 0) {
      val frame = Bitmap.createBitmap(surface.width, surface.height, Bitmap.Config.ARGB_8888)
      val timeout = Runnable { startRelaunch() }
      try {
        PixelCopy.request(surface, frame, { result ->
          fpsHandler.removeCallbacks(timeout)
          if (result != PixelCopy.SUCCESS) {
            startRelaunch()
          } else {
            Thread {
              val file = RelaunchActivity.heldFrame(this)
              runCatching { file.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
              runOnUiThread { startRelaunch() }
            }.start()
          }
        }, fpsHandler)
        fpsHandler.postDelayed(timeout, RELAUNCH_COPY_MS)
        return
      } catch (e: IllegalArgumentException) {
        Log.w(TAG, "relaunch: the frame can't be copied: ${e.message}")
      }
    }
    startRelaunch()
  }

  private var relaunchStarted = false

  private fun startRelaunch() {
    if (relaunchStarted) return
    relaunchStarted = true
    val uri = discUri?.toString() ?: intent.getStringExtra(EXTRA_DVD_URI)
    startActivity(
      Intent(this, RelaunchActivity::class.java)
        .putExtra(EXTRA_DVD_URI, uri)
        .putExtra(EXTRA_NETWORK_DISC, intent.getStringExtra(EXTRA_NETWORK_DISC))
        .putExtra(EXTRA_BOOT_RAM, runningRamMb())
        .putExtra(EXTRA_CONTROL_SESSION, controlSession())
        .putExtra(EXTRA_SESSION_TOUCH_PROFILE, sessionTouchProfile?.id)
        .putExtra(EXTRA_SESSION_RAM_REQUESTED, bootRamRequested)
        .putExtra(EXTRA_SESSION_READ_TIMING, bootReadTiming.id)
        .putExtra(
          LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY,
          intent.getBooleanExtra(LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY, false),
        )
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
      RelaunchActivity.noTransition(this).toBundle(),
    )
    finish()
    RelaunchActivity.noCloseTransition(this)
    android.os.Process.killProcess(android.os.Process.myPid())
  }

  /**
   * After a relaunch: the frame the game left on screen, and over it for a
   * savestate's load its loading dialog, until this core shows a frame of its
   * own. Before that the core starts, builds its cached shaders and loads the
   * state, the game at 0 fps.
   */
  private var heldView: ImageView? = null
  private var loadingDialog: LoadingDialog? = null
  /** The Wi-Fi multicast lock, while the game runs on the LAN (data/Network.kt). */
  private var multicastLock: WifiManager.MulticastLock? = null
  private var heldSince = 0L
  private val heldRunnable = object : Runnable {
    override fun run() {
      if (heldView == null && loadingDialog == null) {
        return
      }
      val shown = nativeGetFrameShown()
      if (shown || SystemClock.uptimeMillis() - heldSince > HELD_MAX_MS) {
        heldView?.let { view ->
          if (shown && view is LibraryCoverView && view.animated && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            view.animate().alpha(0f).setDuration(135L).withEndAction { mLayout?.removeView(view) }.start()
          } else mLayout?.removeView(view)
        }
        loadingDialog?.dismiss()
        heldView = null
        loadingDialog = null
        RelaunchActivity.heldFrame(this@NativeCoreActivity).delete()
        return
      }
      fpsHandler.postDelayed(this, HELD_POLL_MS)
    }
  }

  /** Continue the library transform in this process, without blocking startup or replaying the animation. */
  private inner class LibraryCoverView(private val bitmap: Bitmap) : ImageView(this@NativeCoreActivity) {
    private val source = intent.getFloatArrayExtra(EXTRA_LIBRARY_ORIGIN)?.takeIf { it.size == 4 }
    private val started = intent.getLongExtra(EXTRA_LIBRARY_STARTED, 0L)
    val animated = started > 0L
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val destination = android.graphics.RectF()

    init { setBackgroundColor(Color.BLACK) }

    override fun onDraw(canvas: android.graphics.Canvas) {
      if (width <= 0 || height <= 0) return
      val w = width.toFloat()
      val h = height.toFloat()
      val origin = source?.let { CoverRect(it[0] * w, it[1] * h, it[2] * w, it[3] * h) }
        ?: CoverRect(0f, 0f, w * .25f, h * .38f)
      val elapsed = if (animated) SystemClock.uptimeMillis() - started else LIBRARY_FLIGHT_MS
      val rect = libraryFlight(CoverSize(w, h), origin, elapsed)
      val scale = minOf(rect.width / bitmap.width, rect.height / bitmap.height)
      val dx = bitmap.width * scale / 2
      val dy = bitmap.height * scale / 2
      destination.set(rect.center.x - dx, rect.center.y - dy, rect.center.x + dx, rect.center.y + dy)
      canvas.drawBitmap(bitmap, null, destination, paint)
      if (elapsed < LIBRARY_FLIGHT_MS) postInvalidateOnAnimation()
    }
  }

  /** state: the savestate being loaded, or null (the title's own reboot). */
  private fun showHeldFrame(state: String?, launchCover: Bitmap? = null) {
    val layout = mLayout ?: return
    (launchCover ?: BitmapFactory.decodeFile(RelaunchActivity.heldFrame(this).path))?.let { frame ->
      val v = if (launchCover != null) LibraryCoverView(frame) else ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        setImageBitmap(frame)
      }
      v.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
      layout.addView(v, minOf(1, layout.childCount))   /* over the game's surface, under the controls */
      heldView = v
    }
    if (state != null) {
      loadingDialog = LoadingDialog(this, state).also { it.show() }
    }
    if (heldView != null || loadingDialog != null) {
      heldSince = SystemClock.uptimeMillis()
      fpsHandler.postDelayed(heldRunnable, HELD_POLL_MS)
    }
  }

  private fun closeEditor() {
    onScreenController?.editing = false
    editorBar?.let { mLayout?.removeView(it) }
    editorBar = null
    syncPause()
    updateControllerVisibility()
  }

  private fun registerGameBackCallback() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      onBackInvokedDispatcher.registerOnBackInvokedCallback(
        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
        object : OnBackAnimationCallback {
          private var fromButton = false

          override fun onBackStarted(backEvent: BackEvent) {
            fromButton = backEvent.touchX.isNaN() ||
              (backEvent.swipeEdge != BackEvent.EDGE_LEFT && backEvent.swipeEdge != BackEvent.EDGE_RIGHT)
          }

          override fun onBackCancelled() {
            fromButton = false
          }

          override fun onBackInvoked() {
            val openPauseMenu = fromButton
            fromButton = false
            onBack(openPauseMenu)
          }
        },
      )
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
        onBack(openPauseMenu = false)
      }
    }
  }

  /* Back still cancels controller editing or calibration. Only an explicit button pauses gameplay. */
  private fun onBack(openPauseMenu: Boolean) {
    if (calibration.trial) { calibration.cancel();return }
    if (editorBar != null) {
      onScreenController?.reloadLayout()
      closeEditor()
    } else if (openPauseMenu) {
      showMenu()
    }
  }

  @Deprecated("Legacy system navigation does not distinguish an edge swipe from a button.")
  override fun onBackPressed() = onBack(openPauseMenu = false)

  /*
   * Legacy Android can inject KEYCODE_BACK for navigation gestures. Keep real
   * keys ahead of SDL, including handheld Back keys and Xbox Back bindings.
   */
  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if(calibration.trial) {
      if(event.action==KeyEvent.ACTION_UP && event.keyCode in listOf(KeyEvent.KEYCODE_BACK,KeyEvent.KEYCODE_BUTTON_B)) calibration.cancel()
      return true
    }
    val padRouter = router
    if (editorBar == null && menuDialogs == 0 && Controllers.isGameController(event.device) &&
      gameRoomVoice?.handleController(event) == true) return true
    if (editorBar == null && menuDialogs == 0) {
      if (event.action == KeyEvent.ACTION_DOWN && !event.isCanceled && event.repeatCount == 0 &&
        keyboardUsed != event.deviceId && KeyboardPad.isKeyboard(event) && KeyboardPad.isPhysicalKeyboard(event.device)) {
        keyboardUsed = event.deviceId
        updateControllerVisibility()
        syncGyroscope()
      }
      if (padRouter?.onKeyboard(event) { action, held ->
        if (action.held) heldHotkey(action, event.deviceId, held, fromKeyboard = KeyboardPad.isKeyboard(event))
        else runHotkey(action)
      } == true) return true
      val selectOpensMenu = padRouter?.menuOnSelect(event) == true
      val gamepad = Controllers.isGameController(event.device) || selectOpensMenu
      val direct = experience.directShortcutKey(event, gamepad)
      if (direct != null &&
        experience.onKey(event, directKey = direct, gamepad = gamepad, selectOpensMenu = selectOpensMenu) {
          padRouter?.onKey(it)
        }) return true
      if (padRouter?.bindsMacroKey(event) == true && padRouter.onKey(event)) return true
      if (gamepad && experience.onKey(event, selectOpensMenu = selectOpensMenu) { padRouter?.onKey(it) }) return true
    }
    if (event.keyCode == KeyEvent.KEYCODE_BACK && router?.bindsKey(event) != true) {
      if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
        val virtualNavigation = event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD &&
          (event.flags and KeyEvent.FLAG_VIRTUAL_HARD_KEY) != 0
        onBack(openPauseMenu = !virtualNavigation)
      }
      return true
    }
    /* A controller's keys go to its player through its mapping, before SDL
     * (which reads none with the router); its guide button, unbound, opens
     * the menu. */
    if (editorBar == null && router?.onKey(event) == true) {
      return true
    }
    if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE && Controllers.isGameController(event.device)) {
      if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
        val voice = gameRoomVoice?.takeIf { it.available }
        if (voice != null && event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) {
          voice.toggle()
        } else {
          showMenu()
        }
      }
      return true
    }
    return super.dispatchKeyEvent(event)
  }

  /* A controller's sticks, triggers and hat, likewise. */
  override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
    if(calibration.trial) return true
    if (editorBar == null && menuDialogs == 0 && Controllers.isGameController(event.device) &&
      gameRoomVoice?.handleHat(event) == true) return true
    if (editorBar == null && router?.onMotion(event, if (menuDialogs == 0) ::showMenu else null) == true) {
      return true
    }
    return super.dispatchGenericMotionEvent(event)
  }

  override fun onInputDeviceAdded(deviceId: Int) = onControllersChanged()
  override fun onInputDeviceRemoved(deviceId: Int) {
    if (keyboardUsed == deviceId) keyboardUsed = null
    gameRoomVoice?.controllerRemoved(deviceId)
    if (loupe.owner == deviceId) stopLoupe()
    if (fastForwardOwner == deviceId) stopFastForward()
    experience.forgetKeys(deviceId)
    onControllersChanged()
  }
  override fun onInputDeviceChanged(deviceId: Int) = onControllersChanged()

  private fun onControllersChanged() {
    router?.reassign()
    loupe.owner?.let {
      if (router?.assignment?.containsKey(it) != true && !KeyboardPad.isPhysicalKeyboard(InputDevice.getDevice(it))) stopLoupe()
    }
    syncPads()
    updateControllerVisibility()
    syncGyroscope()
  }

  /** The on-screen controller's whole state, sent to the core on every change. */
  private class OverlayBridge : OnScreenController.ControllerListener {
    private var buttons = 0
    private var analog = 0
    private var lx = 0f
    private var ly = 0f
    private var rx = 0f
    private var ry = 0f
    private var held = emptySet<OverlayButton>()
    private var gyroMode = GyroscopeMode.OFF
    private var gx = 0f
    private var gy = 0f

    fun setGyroscope(mode: GyroscopeMode, x: Float, y: Float) {
      if (gyroMode == mode && gx == x && gy == y) return
      gyroMode = mode
      gx = x
      gy = y
      send()
    }

    override fun onButtonsChanged(pressed: Set<OverlayButton>) {
      held = pressed
      buttons = 0
      analog = 0
      for (button in pressed) {
        buttons = buttons or when (button) {
          OverlayButton.DPAD_UP -> PAD_UP
          OverlayButton.DPAD_DOWN -> PAD_DOWN
          OverlayButton.DPAD_LEFT -> PAD_LEFT
          OverlayButton.DPAD_RIGHT -> PAD_RIGHT
          OverlayButton.START -> PAD_START
          OverlayButton.BACK -> PAD_BACK
          OverlayButton.LEFT_STICK_BUTTON -> PAD_LTHUMB
          OverlayButton.RIGHT_STICK_BUTTON -> PAD_RTHUMB
          else -> 0
        }
        analog = analog or when (button) {
          OverlayButton.A -> 1 shl 0
          OverlayButton.B -> 1 shl 1
          OverlayButton.X -> 1 shl 2
          OverlayButton.Y -> 1 shl 3
          OverlayButton.BLACK -> 1 shl 4
          OverlayButton.WHITE -> 1 shl 5
          else -> 0
        }
      }
      send()
    }

    override fun onStickMoved(stick: OnScreenController.Stick, x: Float, y: Float) {
      if (stick == OnScreenController.Stick.LEFT) { lx = x; ly = y } else { rx = x; ry = y }
      send()
    }

    private fun send() {
      val steer = gyroMode == GyroscopeMode.STEERING && lx == 0f && ly == 0f
      val aim = gyroMode == GyroscopeMode.AIMING && rx == 0f && ry == 0f
      nativeSetOverlayPad(buttons, analog, if (steer) gx else lx,
        vertical(OverlayButton.LEFT_STICK_UP, OverlayButton.LEFT_STICK_DOWN, ly),
        if (aim) gx else rx, vertical(OverlayButton.RIGHT_STICK_UP, OverlayButton.RIGHT_STICK_DOWN, if (aim) gy else ry),
        if (OverlayButton.LEFT_TRIGGER in held) 1f else 0f, if (OverlayButton.RIGHT_TRIGGER in held) 1f else 0f)
    }

    private fun vertical(up: OverlayButton, down: OverlayButton, axis: Float): Float = when {
      up in held && down in held -> 0f
      up in held -> -1f
      down in held -> 1f
      else -> axis
    }
  }

  companion object {
    private const val TAG = "hakuX-native"
    const val EXTRA_DVD_URI = "dvdUri"
    internal const val EXTRA_NETWORK_DISC = "networkDisc"
    /** Boot the XBE of the saved launch data page (a title's XLaunchNewImage). */
    const val EXTRA_RELAUNCH = "relaunch"
    /** Boot into the savestate at this path (SaveStates' Load state). */
    const val EXTRA_BOOT_RAM = "boot_ram_mb"
    const val EXTRA_LOADSTATE = "loadstate"
    internal const val EXTRA_ANIMATED_LIBRARY_LAUNCH = "animated_library_launch"
    internal const val EXTRA_LIBRARY_COVER = "library_cover"
    internal const val EXTRA_LIBRARY_ORIGIN = "library_origin"
    internal const val EXTRA_LIBRARY_STARTED = "library_started"
    internal const val EXTRA_REWIND_SESSION = "rewind_session"
    internal const val EXTRA_SESSION_TOUCH_PROFILE = "session_touch_profile"
    internal const val EXTRA_CONTROL_SESSION = "control_session"
    private const val SESSION_CONTROLS_SHOWN = "controls_shown"
    private const val SESSION_KEYBOARD_DEVICE = "keyboard_device"
    internal const val EXTRA_SESSION_RAM_REQUESTED = "session_ram_requested"
    internal const val EXTRA_SESSION_READ_TIMING = "session_read_timing"
    /** RelaunchActivity: the game started again from the start (no launch data, no savestate). */
    private const val PICK_TRAINER = 0x422
    private const val EXPORT_FRAME_DIAGNOSTICS = 0x423
    const val EXTRA_RESTART = "restart"
    /** The dashboard's title ID (xboxdash.xbe's certificate): its settings and savestates' key. */
    private const val DASHBOARD_TITLE_ID = 0xFFFE0000L

    /* native/dev/usb.h NC_PAD_* */
    private const val PAD_UP = 0x01
    private const val PAD_DOWN = 0x02
    private const val PAD_LEFT = 0x04
    private const val PAD_RIGHT = 0x08
    private const val PAD_START = 0x10
    private const val PAD_BACK = 0x20
    private const val PAD_LTHUMB = 0x40
    private const val PAD_RTHUMB = 0x80

    private const val FPS_INTERVAL_MS = 500L
    /** The FPS and stutter lines' update held back (OverlayPacer): tried again this soon. */
    private const val LINES_RETRY_MS = 50L
    private const val STATE_POLL_MS = 500L
    private const val RUMBLE_INTERVAL_MS = 50L
    /** The relaunch's frame copy: how long it may take before the restart goes on without it. */
    private const val RELAUNCH_COPY_MS = 1000L
    /** The held frame after a relaunch: checked this often, kept at most this long. */
    private const val HELD_POLL_MS = 30L
    private const val HELD_MAX_MS = 20000L
    const val PREF_UNCAP = "uncap_fps"
    const val PREF_ASYNC_SHADERS = "async_shaders"
    const val PREF_PREBUILD_SHADERS = "prebuild_shaders"
    const val PREF_SHOW_HITCHES = "show_hitches"
    const val PREF_SCALE = "render_scale"
    const val DEFAULT_SCALE = 1
    const val PREF_ASPECT = "aspect_ratio"
    const val ASPECT_AUTO = "auto"

    const val PREF_FXAA = "fxaa"
    const val PREF_UPSCALE = "upscale_filter"
    const val UPSCALE_BILINEAR = "bilinear"
    const val UPSCALE_SGSR = "sgsr"
    const val UPSCALE_FSR = "fsr"

    /** FPS, average/last ms, PB mode; clock percent and status (0 unavailable, 1 warming, 2 ready, 3 paused). */
    @JvmStatic
    external fun nativeGetFrameStats(): FloatArray?
    @JvmStatic external fun nativeGetProblemStats(): LongArray?
    @JvmStatic external fun nativeGetPresentationStats(forReport: Boolean): LongArray?
    @JvmStatic private external fun nativeGetFrameDiagnostics(): IntArray?
    @JvmStatic private external fun nativeSetFrameDiagnostics(enabled: Boolean)

    @JvmStatic external fun nativeMeasureStart()
    @JvmStatic external fun nativeMeasureEnd(): DoubleArray
    @JvmStatic external fun nativeRendererCapabilities(): String?
    @JvmStatic external fun nativeSetPostShader(mode:Int)
    @JvmStatic external fun nativeSetPostShaderControls(values:IntArray)
    @JvmStatic external fun nativePostShaderStatus(): Int
    @JvmStatic external fun nativeSlangAvailable(): Boolean
    @JvmStatic external fun nativeSlangStatus(): Int
    @JvmStatic external fun nativeSetSlangPreset(path: String?)
    @JvmStatic external fun nativeSetMoviePolicy(mode:Int)
    @JvmStatic external fun nativeSetDynamicResolution(min:Int,max:Int,target:Int)
    @JvmStatic external fun nativeToggleMovie():Boolean

    /** Why the game can't run on this device (the GPU driver, or the game), or null. */
    @JvmStatic
    external fun nativeGetFatal(): String?

    /** Whose fault that is: FATAL_DRIVER (1), the game (2), a savestate (3),
     * the driver losing the GPU while the game ran (4), or 0. */
    @JvmStatic
    external fun nativeGetFatalKind(): Int

    /** nativeGetFatalKind (native/hle/hle_native.h NC_FATAL_*). */
    private const val FATAL_DRIVER = 1
    private const val FATAL_STATE = 3
    private const val FATAL_GPU_LOST = 4
    private const val FATAL_BOOT = 5

    /** The core stopped to boot another of the title's XBEs. */
    @JvmStatic
    external fun nativeGetRelaunch(): Boolean

    /** The core stopped as the title left (to the dashboard, a reboot, a shutdown). */
    @JvmStatic
    external fun nativeGetQuit(): Boolean

    /** The players with a controller plugged in (bit n: player n + 1); the core plugs and pulls them. */
    @JvmStatic
    external fun nativeSetPads(mask: Int)

    /** A console on the network with this one's identity: its address, once each; null when no new one. */
    @JvmStatic
    external fun nativeTakeTwinConsole(): String?

    /** A title frame has been on screen. */
    @JvmStatic
    external fun nativeGetFrameShown(): Boolean
    @JvmStatic
    private external fun nativeCompatibilityStatus(): String?

    /** The HLE GPU's stutter and hang monitor lines ("": nothing to show). */
    @JvmStatic
    external fun nativeGetHleHitches(): String

    /** How long the GPU has been on the game's work without running out of it, in ms (0: out now). */
    @JvmStatic
    external fun nativeGpuBusyMs(): Int

    /** A moment of idle GPU for a window frame waiting behind the game's work (OverlayPacer). */
    @JvmStatic
    external fun nativeGpuGap()

    /** The cached shaders' build before the game: {built, to build}, {0, 0} when none runs. */
    @JvmStatic
    external fun nativeGetShaderBuild(): IntArray?

    @JvmStatic
    external fun nativeSetOverlayPad(
      buttons: Int, analogMask: Int, lx: Float, ly: Float, rx: Float, ry: Float, lt: Float, rt: Float,
    )

    /** A player's Duke from its physical controller (PadRouter): NC_PAD_* buttons, analog bytes, sticks. */
    private const val GUN_CLEAR = 0
    private const val GUN_RELEASE = 1
    private const val GUN_AIM = 2
    private const val GUN_RELOAD = 3
    private const val GUN_START = 4
    private const val GUN_BACK = 5

    @JvmStatic
    external fun nativeLightGun(command: Int, x: Float, y: Float)
    @JvmStatic external fun nativeSetPicture(values: IntArray)

    @JvmStatic
    external fun nativeSetPad(player: Int, buttons: Int, analog: Long, lx: Int, ly: Int, rx: Int, ry: Int)

    /** The rumble the title last sent to a player: left << 16 | right. */
    @JvmStatic
    external fun nativeGetRumble(player: Int): Int

    /** The emulation paused (onPause) or resumed (onResume). */
    @JvmStatic
    external fun nativeSetPaused(paused: Boolean)
    @JvmStatic private external fun nativeSetFrameGeneration(enabled: Boolean)

    @JvmStatic private external fun nativeSetGameSpeed(percent: Int)

    @JvmStatic external fun nativeSetOutputVolume(volume: Int, muted: Boolean)
    @JvmStatic external fun nativeSetFraming(values: IntArray)
    @JvmStatic external fun nativeSetLoupe(enabled: Boolean, x: Int, y: Int)

    /** Saves the running game to path (not on the UI thread): null, or why it couldn't. */
    @JvmStatic
    external fun nativeSaveState(path: String): String?

    @JvmStatic
    private external fun nativeSaveRewindState(path: String): String?

    @JvmStatic
    private external fun nativeSetRewindAudioBuffer(enabled: Boolean)

    @JvmStatic
    private external fun nativeRewindAudioReady(): Boolean

    /** Whether the savestate at path can load into this game: null, or why not. */
    @JvmStatic
    external fun nativeStateCheck(path: String): String?

    /** debug: a new debug.hakux.state request ("save:<slot>", "load:<slot>"), or null. */
    @JvmStatic
    external fun nativeTakeStateRequest(): String?

    /** Savestates work for the running game (push-buffer mode). */
    @JvmStatic
    external fun nativeStatesAvailable(): Boolean

    @JvmStatic external fun nativeTrainerInfo(path: String): Array<String>?

    /** A cheat of the run's manifest (its index there) on or off. */
    @JvmStatic
    external fun nativeSetCheat(index: Int, on: Boolean)

    @JvmStatic
    external fun nativeTriggerCheat(index: Int)
  }
}
