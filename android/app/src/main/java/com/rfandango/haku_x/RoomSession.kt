package com.rfandango.haku_x

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.RelativeLayout
import android.widget.TextView
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeGetFrameShown
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.data.GameOverrides
import com.rfandango.haku_x.data.Network
import com.rfandango.haku_x.online.GameRoomVoice
import com.rfandango.haku_x.online.RoomClient
import com.rfandango.haku_x.online.RoomControlService
import com.rfandango.haku_x.online.RoomRun
import com.rfandango.haku_x.online.showGameDiagnostics
import com.rfandango.haku_x.ui.PauseActionId
import java.io.File

/** Owns the room service, voice overlay, guide callbacks and LAN multicast lifetime. */
internal class RoomSession(
  private val activity: NativeCoreActivity,
  private val fpsHandler: Handler,
  private val layout: () -> ViewGroup?,
  private val canShowGuide: () -> Boolean,
) {
  val active get() = activeRoomRun != null
  val voice get() = gameRoomVoice
  private var multicastLock: WifiManager.MulticastLock? = null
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
      if (initialRoomGuide || !canShowGuide()) return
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

  fun connect() = with(activity) {
    if (RoomClient.origin.isNotEmpty()) RoomRun.open(this, intent.getStringExtra(RoomRun.EXTRA))?.let { run ->
      activeRoomRun = run
      if (BuildConfig.ONLINE_VOICE) {
        gameRoomVoice = GameRoomVoice(this).also { voice ->
          layout()?.addView(voice.view, RelativeLayout.LayoutParams(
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
    if (AppPrefs(this).networkMode == AppPrefs.NET_LAN) {
      multicastLock = Network.multicastLock(this)
    }
  }

  fun resume() {
    if (activeRoomRun != null && !initialRoomGuide) fpsHandler.post(waitForRoomGuide)
  }

  fun pause() {
    fpsHandler.removeCallbacks(waitForRoomGuide)
    hideRoomGuide()
    gameRoomVoice?.stopTalking()
  }

  fun close() {
    pause()
    roomDiagnostics?.dismiss()
    gameRoomVoice?.dispose()
    gameRoomVoice = null
    if (roomBound) activity.unbindService(roomControl)
    roomBound = false
    multicastLock?.release()
    multicastLock = null
    activeRoomRun = null
  }

  fun addActions(item: (PauseActionId, Int, () -> Unit) -> Unit) {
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
          roomDiagnostics = showGameDiagnostics(activity, run.directory, roomLaunchAt)
        }
      }
    }
  }

  private fun showRoomGuide(run: RoomRun) {
    val parent = layout() ?: return
    hideRoomGuide()
    val density = activity.resources.displayMetrics.density
    val padding = (12 * density).toInt()
    val hint = TextView(activity).apply {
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
      contentDescription = activity.getString(R.string.online_room_guide_a11y, text)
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


  /** Called on the SDL thread. Room runs and staged System Link tests must skip the mod manifest. */
  fun appendNetwork(args: MutableList<String>, state: String?, relaunch: Boolean, gameKey: () -> String): Boolean = with(activity) {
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
    val onlineDirectory = if (state == null && !relaunch) {
      if (roomRequested)
        roomRun?.takeUnless { it.xboxLive }?.directory
      else stagedOnlineM0(gameKey)
    } else null
    if (onlineDirectory != null) {
      // The staged test always uses an unmodified disc. The normal mod
      // manifest can be present even when all of the bundled mods are off.
      args += "online-m0=${onlineDirectory.absolutePath}"
      Log.i("hakuX-native", "Online: System Link transport selected")
    } else if (roomRequested && !liveRoom) {
      args += "net=off"
    }
    allowsModManifest(roomRequested, onlineDirectory)
  }

  internal companion object {
    fun allowsModManifest(roomRequested: Boolean, onlineDirectory: File?) =
      !roomRequested && onlineDirectory == null
  }

  private fun stagedOnlineM0(gameKey: () -> String): File? {
    if (!BuildConfig.DEBUG || !BuildConfig.ONLINE_M0 ||
      gameKey() != GameOverrides.gameKey(0x4D530064L, 3L, null)) return null
    val root = File(activity.noBackupFilesDir, "online-m0")
    val selector = File(root, "active")
    if (selector.length() != 32L) return null
    val session = runCatching { selector.readText(Charsets.US_ASCII) }.getOrNull()
    if (session?.matches(Regex("[0-9a-f]{32}")) != true) return null
    return File(root, session).takeIf { it.isDirectory }
  }

}
