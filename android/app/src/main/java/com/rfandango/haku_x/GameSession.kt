package com.rfandango.haku_x

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.util.Log
import android.view.PixelCopy
import android.widget.Toast
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_BOOT_RAM
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_CONTROL_SESSION
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_DVD_URI
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_LOADSTATE
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_NETWORK_DISC
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_RELAUNCH
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_RESTART
import com.rfandango.haku_x.NativeCoreActivity.Companion.EXTRA_REWIND_SESSION
import com.rfandango.haku_x.data.AppPrefs
import com.rfandango.haku_x.online.RoomRun

internal enum class ExitDestination { LIBRARY, APP, FRONTEND }

/** Process transitions belong to this activity instance. SDL remains the caller of runCore. */
internal class GameSession(
  private val activity: NativeCoreActivity,
  private val fpsHandler: Handler,
  private val disc: () -> String?,
  private val controls: () -> Bundle,
  private val sessionExtras: Intent.() -> Unit,
) {
  private val intent get() = activity.intent
  private val launchedExternally get() = intent.getBooleanExtra(LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY, false)
  var relaunchStarted = false
    private set
  var relaunching = false
    private set
  internal companion object {
    private const val TAG = "hakuX-native"
    private const val RELAUNCH_COPY_MS = 1000L

    // The HDD must remain unchanged across a state restore or a title's XBE transition.
    fun syncBeforeBoot(loadingState: Boolean, relaunch: Boolean) = !loadingState && !relaunch
  }

  fun runCore(key: String, run: () -> Unit) {
    val id = key.substringBefore('.').uppercase(java.util.Locale.ROOT)
    if (syncBeforeBoot(intent.hasExtra(EXTRA_LOADSTATE), intent.getBooleanExtra(EXTRA_RELAUNCH, false))) {
      com.rfandango.haku_x.data.CloudGameData.beforeLaunch(activity, id)
    }
    try {
      com.rfandango.haku_x.data.hdd.UserDataArchive.withGuest(activity) { run() }
    } finally {
      com.rfandango.haku_x.data.CloudGameDataJob.schedule(activity)
    }
  }

  fun restart(leaveRoom: () -> Unit) {
    if (intent.hasExtra(RoomRun.EXTRA)) return leaveRoom()
    transition(cold = true)
  }

  fun restore(path: String, memory: Int?, rewindSession: String?) {
    if (intent.hasExtra(RoomRun.EXTRA)) {
      Toast.makeText(activity, R.string.online_room_state_unavailable, Toast.LENGTH_LONG).show()
      return
    }
    transition(path = path, memory = memory, rewindSession = rewindSession)
  }

  private fun transition(cold: Boolean = false, path: String? = null, memory: Int? = null, rewindSession: String? = null) {
    if (relaunchStarted || activity.isDestroyed || activity.isFinishing) return
    relaunchStarted = true
    if (cold) RelaunchActivity.heldFrame(activity).delete()
    val next = Intent(activity, RelaunchActivity::class.java)
      .putExtra(EXTRA_DVD_URI, disc() ?: intent.getStringExtra(EXTRA_DVD_URI))
      .putExtra(EXTRA_NETWORK_DISC, intent.getStringExtra(EXTRA_NETWORK_DISC))
      .putExtra(EXTRA_CONTROL_SESSION, controls())
      .putExtra(LauncherActivity.EXTRA_LAUNCHED_EXTERNALLY, launchedExternally)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    if (cold) next.putExtra(EXTRA_RESTART, true)
    else {
      next.sessionExtras()
      if (memory != null) next.putExtra(EXTRA_BOOT_RAM, memory)
      if (path != null) next.putExtra(EXTRA_LOADSTATE, path).putExtra(EXTRA_REWIND_SESSION, rewindSession)
    }
    activity.startActivity(next, RelaunchActivity.noTransition(activity).toBundle())
    activity.finish()
    RelaunchActivity.noCloseTransition(activity)
    android.os.Process.killProcess(android.os.Process.myPid())
  }

  private fun startRelaunch() {
    if (!relaunchStarted && !activity.isDestroyed) transition(memory = activity.runningRamMb())
  }

  fun relaunchCore(surface: android.view.SurfaceView?) {
    if (relaunching) return
    relaunching = true
    Log.i(TAG, "relaunch: the title launched another XBE; starting the core again")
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
              val file = RelaunchActivity.heldFrame(activity)
              runCatching { file.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
              activity.runOnUiThread { startRelaunch() }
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

  fun exit(destination: ExitDestination, dashboard: Boolean) = with(activity) {
    com.rfandango.haku_x.data.CloudGameDataJob.schedule(this)
    when (destination) {
      ExitDestination.LIBRARY -> {
        startActivity(
          Intent(this, LauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .apply {
              if (!launchedExternally && !dashboard) {
                putExtra(LauncherActivity.EXTRA_RETURN_GAME, AppPrefs(activity).lastGameUri?.toString())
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
}
