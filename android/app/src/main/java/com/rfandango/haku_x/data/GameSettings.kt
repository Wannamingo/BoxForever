package com.rfandango.haku_x.data

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import com.rfandango.haku_x.NativeCoreActivity
import java.util.Locale

/** The settings a game can override; the rest are the app's for every game. */
enum class GameSetting(val key: String) {
  UNCAPPED("uncapped"),
  FPS_LIMIT("fps_limit"),
  RENDER_SCALE("render_scale"),
  ASYNC_SHADERS("async_shaders"),
  PREBUILD_SHADERS("prebuild_shaders"),
  ASPECT("aspect"),
  HORPLUS("horplus"),
  FXAA("fxaa"),
  UPSCALE("upscale"),
  BRIGHTNESS("picture_brightness"),
  CONTRAST("picture_contrast"),
  SATURATION("picture_saturation"),
  GAMMA("picture_gamma"),
  SHARPNESS("picture_sharpness"),
  RAM_MB("ram_mb"),
  READ_TIMING("read_timing"),
  LANGUAGE("language"),
  SCREEN_FORMAT("screen_format"),
  VIDEO_480P("480p"),
  VIDEO_720P("720p"),
  VIDEO_1080I("1080i"),
  PAL60("pal60"),
  VBLANK_50("vblank50"),
  VBLANK_60("vblank60"),
  AV_PACK("av_pack"),
  TOUCH_LIGHT_GUN("touch_light_gun"),
  TOUCH_PROFILE("touch_profile"),
  RACING_GYRO("racing_gyro"),
  RACING_STEERING("racing_steering"),
  RACING_BINDINGS("racing_bindings"),
}

enum class GyroscopeMode(val id: String) {
  OFF("off"), STEERING("steering"), AIMING("aiming");

  companion object {
    fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: OFF
  }
}

/**
 * One game's overrides, in per_game_settings as "<game>/<setting>" -> value;
 * a setting without one follows the app's. A game is its disc's title ID and
 * certificate version (gameKey), so an image converted or moved keeps them;
 * its path when the disc has no ID.
 */
class GameOverrides(context: Context, val game: String) {
  private val sp = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
  /** The bare title ID the overrides were kept under before the version joined the key. */
  private val legacy = if (!game.startsWith(PATH) && '.' in game) game.substringBefore('.') else null

  init {
    // Overrides from before the version joined the key were the bare title
    // ID's: the first of its discs to open takes them. In the main process
    // only: one written by the game's (its own process) is overwritten by
    // the settings' cached copy; the game's reads them where they are (get).
    if (legacy != null && Application.getProcessName() == context.packageName) {
      val old = GameSetting.entries.mapNotNull { s -> sp.getString("$legacy/${s.key}", null)?.let { s to it } }
      if (old.isNotEmpty()) {
        sp.edit {
          for ((s, value) in old) {
            if (!sp.contains(key(s))) putString(key(s), value)
            remove("$legacy/${s.key}")
          }
        }
      }
    }
  }

  operator fun get(setting: GameSetting): String? {
    val read = { sp.getString(key(setting), null) ?: legacy?.let { sp.getString("$it/${setting.key}", null) } }
    return if (setting == GameSetting.RAM_MB || setting == GameSetting.READ_TIMING) {
      try { read() } catch (_: ClassCastException) { null }
    } else read()
  }

  operator fun set(setting: GameSetting, value: String?) = sp.edit {
    if (value == null) remove(key(setting)) else putString(key(setting), value)
  }

  internal fun saveTouchProfile(profile: TouchControlProfile): Boolean =
    profile in TouchControlProfile.availableForGame(game) &&
      sp.edit().putString(key(GameSetting.TOUCH_PROFILE), profile.id).commit()

  internal fun saveLimits(fps:Int?,scale:Float?):Boolean {
    val editor=sp.edit()
    if(fps!=null) editor.putString(key(GameSetting.FPS_LIMIT),fps.toString())
    if(scale!=null) editor.putString(key(GameSetting.RENDER_SCALE),RenderScale.format(scale))
    return editor.commit()
  }

  internal fun saveAspect(value: String): Boolean =
    sp.edit().putString(key(GameSetting.ASPECT), value).commit()

  internal fun enableXboxWidescreen(): Boolean = sp.edit()
    .putString(key(GameSetting.SCREEN_FORMAT), AppPrefs.FORMAT_WIDESCREEN)
    .putString(key(GameSetting.ASPECT), NativeCoreActivity.ASPECT_AUTO)
    .commit()

  internal fun saveCompatibility(setting: GameSetting, value: String?): Boolean {
    require(setting == GameSetting.RAM_MB || setting == GameSetting.READ_TIMING)
    val edit = sp.edit()
    if (value == null) edit.remove(key(setting)) else edit.putString(key(setting), value)
    return edit.commit()
  }

  internal val racingGyro: Boolean get() = get(GameSetting.RACING_GYRO) == "true"

  internal fun saveRacingGyro(enabled: Boolean): Boolean =
      sp.edit().putString(key(GameSetting.RACING_GYRO), enabled.toString()).commit()

  internal val racingSteering get() = RacingSteering.fromId(get(GameSetting.RACING_STEERING))

  internal fun saveRacingSteering(mode: RacingSteering): Boolean =
      sp.edit().putString(key(GameSetting.RACING_STEERING), mode.id).commit()

  internal val racingBindings get() = RacingBindings.fromStored(get(GameSetting.RACING_BINDINGS))

  internal fun saveRacingBindings(bindings: RacingBindings): Boolean {
    val settingKey = key(GameSetting.RACING_BINDINGS)
    val editor = sp.edit()
    if (bindings == RacingBindings.DEFAULT) editor.remove(settingKey) else editor.putString(settingKey, bindings.encode())
    return editor.commit()
  }

  internal fun setPicturePreview(contrast: Int, gamma: Int): Boolean = sp.edit()
    .putString(key(GameSetting.CONTRAST), PictureControl.CONTRAST.sanitize(contrast).toString())
    .putString(key(GameSetting.GAMMA), PictureControl.GAMMA.sanitize(gamma).toString())
    .commit()

  fun applyGraphicsProfile(profile: GraphicsProfile) = applyMeasured(profile.options)

  fun applyMeasured(options: GraphicsOptions) = sp.edit {
    putString(key(GameSetting.RENDER_SCALE), RenderScale.format(options.scale))
    putString(key(GameSetting.FXAA), options.fxaa.toString())
    putString(key(GameSetting.UPSCALE), options.upscale)
    putString(key(GameSetting.FPS_LIMIT), options.fpsLimit.toString())
  }

  private val driverKey get() = "$game/$GPU_DRIVER_KEY"
  var gpuDriver: String?
    get() = sp.getString(driverKey, null)
    set(value) = sp.edit(commit = true) {
      if (value == null) remove(driverKey) else putString(driverKey, value)
    }

  private val gyroModeKey get() = "$game/$GYROSCOPE_MODE_KEY"
  private val gyroSensitivityKey get() = "$game/$GYROSCOPE_SENSITIVITY_KEY"
  private val padProfilesKey get() = "$game/$PAD_PROFILES_KEY"
  private val keyboardBindingsKey get() = "$game/$KEYBOARD_BINDINGS_KEY"

  internal val keyboardBindings: Map<Int, VirtualPadButton>
    get() = KeyboardBindings.decode(sp.getString(keyboardBindingsKey, null)).orEmpty()

  internal fun saveKeyboardBindings(bindings: Map<Int, VirtualPadButton>): Boolean {
    val edit = sp.edit()
    if (bindings.isEmpty()) edit.remove(keyboardBindingsKey)
    else edit.putString(keyboardBindingsKey, KeyboardBindings.encode(bindings))
    return edit.commit()
  }

  internal var padProfiles: GamePadProfiles
    get() = GamePadProfiles.fromStored(sp.getString(padProfilesKey, null))
    set(value) = sp.edit {
      if (value == GamePadProfiles()) remove(padProfilesKey) else putString(padProfilesKey, value.encode())
    }

  var gyroscopeMode: GyroscopeMode
    get() = GyroscopeMode.fromId(sp.getString(gyroModeKey, null))
    set(value) = sp.edit(commit = true) {
      if (value == GyroscopeMode.OFF) remove(gyroModeKey) else putString(gyroModeKey, value.id)
    }

  var gyroscopeSensitivity: Int
    get() = sp.getString(gyroSensitivityKey, null)?.toIntOrNull()
      ?.takeIf { it in GYROSCOPE_SENSITIVITIES } ?: 100
    set(value) = sp.edit(commit = true) {
      if (value == 100) remove(gyroSensitivityKey) else putString(gyroSensitivityKey, value.toString())
    }

  fun clear(includeOtherSettings: Boolean = true) = sp.edit(commit = true) {
    GameSetting.entries.forEach { remove(key(it)) }
    if (includeOtherSettings) {
      remove(driverKey)
      remove(gyroModeKey)
      remove(gyroSensitivityKey)
      remove(padProfilesKey)
      remove(keyboardBindingsKey)
    }
  }

  internal fun clearSection(fields: List<GameSetting>, driver: Boolean, controls: Boolean): Boolean {
    val edit = sp.edit()
    fields.forEach { edit.remove(key(it)) }
    if (driver) edit.remove(driverKey)
    if (controls) {
      edit.remove(gyroModeKey)
      edit.remove(gyroSensitivityKey)
      edit.remove(keyboardBindingsKey)
    }
    return edit.commit()
  }

  internal fun replaceProfileFields(values: Map<GameSetting, String>): Boolean {
    val edit = sp.edit()
    for (field in GameSetting.entries) {
      val value = values[field]
      if (value == null) edit.remove(key(field)) else edit.putString(key(field), value)
    }
    return edit.commit()
  }

  internal fun replaceSettings(values: Map<GameSetting, String>, driver: String?,
    gyroMode: GyroscopeMode, gyroSensitivity: Int): Boolean {
    val edit = sp.edit()
    for (setting in GameSetting.entries) {
      val value = values[setting]
      if (value == null) edit.remove(key(setting)) else edit.putString(key(setting), value)
    }
    if (driver == null) edit.remove(driverKey) else edit.putString(driverKey, driver)
    if (gyroMode == GyroscopeMode.OFF) edit.remove(gyroModeKey) else edit.putString(gyroModeKey, gyroMode.id)
    if (gyroSensitivity == 100) edit.remove(gyroSensitivityKey) else edit.putString(gyroSensitivityKey, gyroSensitivity.toString())
    return edit.commit()
  }

  val isEmpty: Boolean get() = !sp.contains(driverKey) && !sp.contains(gyroModeKey) &&
    !sp.contains(gyroSensitivityKey) && !padProfiles.enabled && keyboardBindings.isEmpty() &&
      GameSetting.entries.none { sp.contains(key(it)) }

  private fun key(setting: GameSetting) = "$game/${setting.key}"

  companion object {
    const val NAME = "per_game_settings"
    const val GPU_DRIVER_KEY = "gpu_driver"
    const val GYROSCOPE_MODE_KEY = "gyroscope_mode"
    const val GYROSCOPE_SENSITIVITY_KEY = "gyroscope_sensitivity"
    const val PAD_PROFILES_KEY = "pad_profiles"
    internal const val KEYBOARD_BINDINGS_KEY = "keyboard_bindings"
    val GYROSCOPE_SENSITIVITIES = listOf(50, 75, 100, 125, 150, 200)
    private const val PATH = "path:"

    /**
     * A disc's game: "<title ID>.<version>" (54430006.5 and 54430006.6 are
     * Dead or Alive Ultimate's two discs); its path when the disc has no ID.
     */
    fun gameKey(titleId: Long, version: Long, relativePath: String?): String =
      if (titleId != 0L) "%08X.%d".format(Locale.ROOT, titleId, version) else PATH + relativePath.orEmpty()
  }
}

internal object XboxVblank {
  val manualRange = 30..120
  const val AUTO = 0

  fun parse(value: String?): Int? = value?.toIntOrNull()?.takeIf { it == AUTO || it in manualRange }
}

/** What a run uses: the app's settings with the game's overrides on top. */
class RunSettings(private val app: AppPrefs, private val game: GameOverrides?) {
  private fun bool(s: GameSetting, global: Boolean) = game?.get(s)?.toBooleanStrictOrNull() ?: global
  private fun text(s: GameSetting, global: String) = game?.get(s) ?: global

  val uncapped get() = bool(GameSetting.UNCAPPED, app.uncapped)
  val frameRateLimit get() = effectiveFpsLimit(game?.get(GameSetting.FPS_LIMIT), app.frameRateLimit)
  val renderScale get() = RenderScale.parse(game?.get(GameSetting.RENDER_SCALE)) ?: app.renderScale
  val asyncShaders get() = bool(GameSetting.ASYNC_SHADERS, app.asyncShaders)
  val prebuildShaders get() = bool(GameSetting.PREBUILD_SHADERS, app.prebuildShaders)
  val aspectRatio get() = text(GameSetting.ASPECT, app.aspectRatio)
  val horPlus get() = bool(GameSetting.HORPLUS, app.horPlus)
  val horPlusActive get() = horPlus && screenFormat == AppPrefs.FORMAT_NORMAL
  val fxaa get() = bool(GameSetting.FXAA, app.fxaa)
  val upscaleFilter get() = text(GameSetting.UPSCALE, app.upscaleFilter)
  fun picture(control: PictureControl): Int = control.sanitize(
    game?.get(control.setting)?.toIntOrNull() ?: app.picture(control))
  val ramMb get() = XboxMemory.configured(game?.game, game?.get(GameSetting.RAM_MB))
  internal val ramRequested get() = XboxMemory.parse(game?.get(GameSetting.RAM_MB))?.toString() ?: "auto"
  internal val readTimingMode get() = ReadTimingMode.configured(game?.get(GameSetting.READ_TIMING))
  val touchLightGun get() = bool(GameSetting.TOUCH_LIGHT_GUN, false)
  val touchControlProfile get() = TouchControlProfile.forGame(game?.game.orEmpty(), game?.get(GameSetting.TOUCH_PROFILE))
  val racingGyro get() = game?.racingGyro == true
  val racingSteering get() = game?.racingSteering ?: RacingSteering.WHEEL
  internal val racingBindings get() = game?.racingBindings ?: RacingBindings.DEFAULT
  val language get() = text(GameSetting.LANGUAGE, app.language)
  val screenFormat get() = text(GameSetting.SCREEN_FORMAT, app.screenFormat)
  val video480p get() = bool(GameSetting.VIDEO_480P, app.video480p)
  val video720p get() = bool(GameSetting.VIDEO_720P, app.video720p)
  val video1080i get() = bool(GameSetting.VIDEO_1080I, app.video1080i)
  val pal60 get() = bool(GameSetting.PAL60, app.pal60)
  val vblank50 get() = XboxVblank.parse(game?.get(GameSetting.VBLANK_50)) ?: XboxVblank.AUTO
  val vblank60 get() = XboxVblank.parse(game?.get(GameSetting.VBLANK_60)) ?: XboxVblank.AUTO
  val avPack get() = text(GameSetting.AV_PACK, app.avPack)

  fun videoFlags(): Int = AppPrefs.videoFlags(screenFormat, video480p, video720p, video1080i, pal60)
  fun xboxLanguage(): Int = AppPrefs.xboxLanguage(language)
}
