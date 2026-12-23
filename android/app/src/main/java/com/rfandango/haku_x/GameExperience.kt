package com.rfandango.haku_x

import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import android.widget.Toast
import com.rfandango.haku_x.data.*
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** Running-game conveniences, kept separate from emulation/pause ownership. */
class GameExperience(private val activity: NativeCoreActivity, private val gameKey: String, private val capture: ((Bitmap?) -> Unit) -> Unit,
  private val action: (HotkeyAction) -> Unit, private val hold: (HotkeyAction, deviceId: Int, held: Boolean) -> Unit) {
  var options = ExperienceOptions(); private set
  private var sessionVolume: Int? = null
  val volume get() = sessionVolume ?: options[ExperienceSetting.VOLUME]
  private var fastForwardEffects = FastForwardEffects()
  private var fastForwardVhs = false
  private var fastForwardGameGain = 1f
  private val fastForwardAudio = FastForwardAudio(MenuAudioStore(activity)) { gain ->
    fastForwardGameGain = gain
    applyOutputVolume()
  }
  private var bindings = emptyMap<HotkeyAction, Int>()
  private class Keys { val gate = HotkeyGate(); var modifier: KeyEvent? = null; var forwarded = false }
  private val keys = mutableMapOf<Int, Keys>()
  private var lastWarning = 0L
  private var wasHot = false

  fun reload(game: String) {
    val store = ExperienceStore(activity)
    options = store.effective(game); bindings = store.hotkeys()
    fastForwardEffects = store.fastForwardEffects()
    applyOutputVolume()
    NativeCoreActivity.nativeSetPostShaderControls(PostShaders.controls(options, fastForwardVhs))
    if (BuildConfig.SLANG_PRESETS) {
      NativeCoreActivity.nativeSetSlangPreset(SlangPresets(activity).find(store.slangPreset(game))?.file?.path)
    }
    NativeCoreActivity.nativeSetMoviePolicy(options[ExperienceSetting.MOVIE_ASPECT])
    NativeCoreActivity.nativeSetDynamicResolution(
      if (options.enabled(ExperienceSetting.DYNAMIC) && !GameCalibration.isTrial(activity))
        RenderScale.dynamicSteps(options[ExperienceSetting.DYNAMIC_MIN]) else 0,
      RenderScale.dynamicSteps(options[ExperienceSetting.DYNAMIC_MAX]), options[ExperienceSetting.DYNAMIC_TARGET])
    NativeCoreActivity.nativeSetFraming(listOf(ExperienceSetting.CROP_LEFT, ExperienceSetting.CROP_RIGHT,
      ExperienceSetting.CROP_TOP, ExperienceSetting.CROP_BOTTOM, ExperienceSetting.ZOOM,
      ExperienceSetting.SHIFT_X, ExperienceSetting.SHIFT_Y).map { options[it] }.toIntArray())
    @Suppress("DEPRECATION") val display = activity.windowManager.defaultDisplay
    val current = display.mode
    val requested = options[ExperienceSetting.REFRESH_RATE]
    val hz = if (requested == 0 && options.enabled(ExperienceSetting.AUTO_PERFORMANCE))
      AutomaticPerformance.forDevice(activity).fpsLimit else requested
    val selected = display.supportedModes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
      .firstOrNull { kotlin.math.abs(it.refreshRate - hz) < 1f }
    activity.window.attributes = activity.window.attributes.apply {
      preferredDisplayModeId = selected?.modeId ?: 0
      preferredRefreshRate = selected?.refreshRate ?: 0f
    }
  }

  fun setSessionVolume(percent: Int) {
    sessionVolume = percent
    applyOutputVolume()
  }

  private fun applyOutputVolume() {
    NativeCoreActivity.nativeSetOutputVolume(
      (volume * fastForwardGameGain).roundToInt(), options.enabled(ExperienceSetting.MUTE))
  }

  fun syncFastForwardEffects(active: Boolean) {
    val vhs = active && fastForwardEffects.vhs
    if (fastForwardVhs != vhs) {
      fastForwardVhs = vhs
      // The presenter can layer this preset over the current Slang output.
      val shaderOptions = ExperienceStore(activity).effective(gameKey)
      NativeCoreActivity.nativeSetPostShaderControls(PostShaders.controls(shaderOptions, vhs))
    }
    fastForwardAudio.sync(if (active) fastForwardEffects.sound else FastForwardSound.GAME, fastForwardEffects.track)
  }

  fun stopFastForwardAudio() {
    fastForwardAudio.stop()
  }

  fun directShortcutKey(event: KeyEvent, gamepad: Boolean, rewindOnly: Boolean = false): Int? =
    ShortcutButton.eventCode(event, gamepad)?.takeIf { code ->
      bindings.any { (action, bound) -> bound == -code && (!rewindOnly || action.rewind) }
    }

  /** Every prefix is delayed separately per device. Other input devices can only send a bound extra key. */
  fun onKey(event: KeyEvent, rewindOnly: Boolean = false, directKey: Int? = null,
    gamepad: Boolean = true, allowStandalone: Boolean = true, selectOpensMenu: Boolean = false,
    forward: (KeyEvent) -> Unit): Boolean {
    val active = if (!gamepad || rewindOnly || !allowStandalone) bindings.filter { (action, code) ->
      (gamepad || code < 0) && (!rewindOnly || action.rewind) && (allowStandalone || code >= 0)
    } else bindings
    val selectFallback = HotkeyAction.MENU.takeIf { selectOpensMenu && gamepad && allowStandalone && !rewindOnly }
    if (selectFallback == null && active.values.none { it != 0 }) return false
    if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
    val session = keys.getOrPut(event.deviceId) { Keys() }
    if (event.keyCode == HotkeyGate.MODIFIER && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
      session.modifier = KeyEvent(event); session.forwarded = false
    }
    val result = session.gate.event(directKey ?: event.keyCode, event.action == KeyEvent.ACTION_DOWN,
      event.repeatCount != 0, active, selectFallback)
    if (result.flushModifier) { session.modifier?.let(forward); session.forwarded = true }
    if (event.keyCode == HotkeyGate.MODIFIER && event.action == KeyEvent.ACTION_UP) {
      session.modifier = null; session.forwarded = false
    }
    for ((action, held) in result.held) if (!held || !event.isCanceled) hold(action, event.deviceId, held)
    if (!event.isCanceled) result.action?.let(action)
    return result.consume
  }

  fun forgetKeys(deviceId: Int) { keys.remove(deviceId) }

  fun clearKeys(forward: (KeyEvent) -> Unit) {
    for (session in keys.values) {
      if (session.forwarded) session.modifier?.let { down -> forward(KeyEvent.changeAction(down, KeyEvent.ACTION_UP)) }
      session.gate.clear()
    }
    keys.clear()
  }

  fun checkTemperature(readings: TemperaturePolicy.Readings) {
    if (!options.enabled(ExperienceSetting.THERMAL_WARNING)) return
    val cpu = listOfNotNull(readings.cpu, readings.soc).maxOrNull()
    val battery = readings.battery
    val socLimit = options[ExperienceSetting.SOC_WARNING]
    val batteryLimit = options[ExperienceSetting.BATTERY_WARNING]
    val hot = (cpu != null && cpu >= socLimit) || (battery != null && battery >= batteryLimit)
    val now = SystemClock.elapsedRealtime()
    if (hot && (!wasHot || now - lastWarning > 300_000L)) {
      val values = listOfNotNull(if (cpu != null && cpu >= socLimit) "CPU/SoC %.0f°C".format(Locale.ROOT, cpu) else null,
        if (battery != null && battery >= batteryLimit) "BAT %.0f°C".format(Locale.ROOT, battery) else null).joinToString(", ")
      Toast.makeText(activity, activity.getString(R.string.exp_thermal_toast, values), Toast.LENGTH_LONG).show()
      wasHot = true; lastWarning = now
    } else if ((cpu == null || cpu < socLimit - 3) && (battery == null || battery < batteryLimit - 3)) wasHot = false
  }

  fun screenshot() {
    capture { bitmap ->
      if (bitmap == null) { Toast.makeText(activity, R.string.exp_screenshot_failed, Toast.LENGTH_LONG).show(); return@capture }
      Thread {
        val result = runCatching {
          val name = "HakuX-Mali-${System.currentTimeMillis()}.png"
          val saved = if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
              put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png")
              put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/HakuX-Mali"); put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = activity.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
            try {
              resolver.openOutputStream(uri)!!.use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
              check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
              uri
            } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
          } else {
            val folder = File(activity.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "HakuX-Mali").apply { mkdirs() }
            val file = File(folder, name)
            try {
              file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } catch (e: Exception) { file.delete(); throw e }
            androidx.core.content.FileProvider.getUriForFile(activity, activity.packageName + ".game-media", file)
          }
          runCatching {
            com.rfandango.haku_x.data.GameMediaStore(activity).use { it.add(gameKey, saved, "image/png") }
          }.onFailure { android.util.Log.w("BoxForever-media", "Could not index screenshot", it) }
        }
        bitmap.recycle()
        activity.runOnUiThread { Toast.makeText(activity, if (result.isSuccess) R.string.exp_screenshot_saved else R.string.exp_screenshot_failed, Toast.LENGTH_LONG).show() }
      }.start()
    }
  }
}
