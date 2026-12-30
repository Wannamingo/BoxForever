package com.rfandango.haku_x.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.rfandango.haku_x.ReplayBuffer

/** The game process accesses launcher-owned settings here. */
class GameSettingsProvider : ContentProvider() {
  override fun onCreate() = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
    val app = context ?: return null
    if (method == REPLAY_DURATION) {
      return Bundle().apply { putInt(REPLAY_DURATION, AppPrefs(app).replayDuration) }
    }
    if (arg.isNullOrBlank()) return null
    val overrides = GameOverrides(app, arg)
    return when (method) {
      "graphics327" -> {
        if(extras==null) {
          val run=RunSettings(AppPrefs(app),overrides)
          return Bundle().apply { putInt("fps",run.frameRateLimit); putFloat("scale",run.renderScale) }
        }
        val fps=extras.getInt("fps",-1).takeIf { extras.containsKey("fps") }
        val scale=extras.getFloat("scale").takeIf { extras.containsKey("scale") }
        if((fps!=null && fps !in 0..240) || (scale!=null && scale !in RenderScale.choices)) return null
        Bundle().apply { putBoolean(SAVED,overrides.saveLimits(fps,scale)) }
      }
      GET_PAD_PROFILES -> Bundle().apply { putString(GET_PAD_PROFILES, overrides.padProfiles.encode()) }
      GET_KEYBOARD_BINDINGS -> Bundle().apply {
        putString(GET_KEYBOARD_BINDINGS, KeyboardBindings.encode(overrides.keyboardBindings))
      }
      GET_TOUCH_PROFILE -> Bundle().apply {
        putString(PROFILE, overrides[GameSetting.TOUCH_PROFILE])
        putBoolean(RACING_GYRO, overrides.racingGyro)
        putString(RACING_STEERING, overrides.racingSteering.id)
        putString(RACING_BINDINGS, overrides.racingBindings.encode())
      }
      GET_ASPECT -> Bundle().apply { putString(ASPECT, overrides[GameSetting.ASPECT] ?: AppPrefs(app).aspectRatio) }
      SET_ASPECT -> {
        val value = extras?.getString(ASPECT)?.takeIf { it in AppPrefs.ASPECTS } ?: return null
        Bundle().apply { putBoolean(SAVED, overrides.saveAspect(value)) }
      }
      ENABLE_XBOX_WIDESCREEN -> Bundle().apply {
        putBoolean(SAVED, overrides.enableXboxWidescreen())
      }
      SET_TOUCH_PROFILE -> {
        val profile = TouchControlProfile.selection(arg, extras?.getString(PROFILE)) ?: return null
        Bundle().apply { putBoolean(SAVED, overrides.saveTouchProfile(profile)) }
      }
      SET_RACING_GYRO -> {
        if (extras == null || !extras.containsKey(RACING_GYRO)) return null
        Bundle().apply { putBoolean(SAVED, overrides.saveRacingGyro(extras.getBoolean(RACING_GYRO))) }
      }
      SET_RACING_STEERING -> {
        val mode = RacingSteering.entries.firstOrNull { it.id == extras?.getString(RACING_STEERING) } ?: return null
        Bundle().apply { putBoolean(SAVED, overrides.saveRacingSteering(mode)) }
      }
      SET_PICTURE -> {
        if (extras == null || !extras.containsKey(CONTRAST) || !extras.containsKey(GAMMA)) return null
        val saved = overrides.setPicturePreview(extras.getInt(CONTRAST), extras.getInt(GAMMA))
        Bundle().apply { putBoolean(SAVED, saved) }
      }
      else -> null
    }
  }

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
    selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

  companion object {
    private const val GET_PAD_PROFILES = "getPadProfiles"
    private const val GET_KEYBOARD_BINDINGS = "getKeyboardBindings"
    private const val SET_PICTURE = "setPicture"
    private const val GET_TOUCH_PROFILE = "getTouchProfile"
    private const val SET_TOUCH_PROFILE = "setTouchProfile"
    private const val SET_RACING_GYRO = "setRacingGyro"
    private const val SET_RACING_STEERING = "setRacingSteering"
    private const val GET_ASPECT = "getAspect"
    private const val SET_ASPECT = "setAspect"
    private const val ENABLE_XBOX_WIDESCREEN = "enableXboxWidescreen"
    private const val ASPECT = "aspect"
    private const val PROFILE = "profile"
    private const val RACING_GYRO = "racingGyro"
    private const val RACING_STEERING = "racingSteering"
    private const val RACING_BINDINGS = "racingBindings"
    private const val CONTRAST = "contrast"
    private const val GAMMA = "gamma"
    private const val SAVED = "saved"
    private const val REPLAY_DURATION = "replayDuration"

    internal fun padProfiles(context: Context, game: String): GamePadProfiles? = runCatching {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      GamePadProfiles.parse(context.contentResolver.call(endpoint, GET_PAD_PROFILES, game, null)
        ?.getString(GET_PAD_PROFILES))
    }.onFailure { Log.w("hakuX-settings", "Could not read the game's controller mappings", it) }.getOrNull()

    internal fun keyboardBindings(context: Context, game: String): Map<Int, VirtualPadButton> {
      if (game.isBlank()) return emptyMap()
      return runCatching {
        val endpoint = Uri.parse("content://${context.packageName}.game-settings")
        KeyboardBindings.decode(context.contentResolver.call(endpoint, GET_KEYBOARD_BINDINGS, game, null)
          ?.getString(GET_KEYBOARD_BINDINGS))
      }.onFailure { Log.w("hakuX-settings", "Could not read the game's keyboard bindings", it) }
        .getOrNull().orEmpty()
    }

    internal fun replayDuration(context: Context): Int {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      return runCatching {
        context.contentResolver.call(endpoint, REPLAY_DURATION, null, null)
          ?.getInt(REPLAY_DURATION, ReplayBuffer.DEFAULT_SECONDS)
      }.onFailure { Log.w("hakuX-settings", "Could not read the replay duration", it) }
        .getOrNull()?.takeIf { it in ReplayBuffer.DURATIONS } ?: ReplayBuffer.DEFAULT_SECONDS
    }

    internal fun aspect(context: Context, game: String): String? = runCatching {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      context.contentResolver.call(endpoint, GET_ASPECT, game, null)?.getString(ASPECT)
    }.getOrNull()

    internal fun limits(ctx:Context,key:String):Pair<Int,Float>? = runCatching {
      val uri=Uri.parse("content://${ctx.packageName}.game-settings")
      ctx.contentResolver.call(uri,"graphics327",key,null)?.let { it.getInt("fps") to it.getFloat("scale") }
    }.getOrNull()
    internal fun graphics(ctx:Context,key:String,fps:Int?,scale:Float?):Boolean = runCatching {
      val uri=Uri.parse("content://${ctx.packageName}.game-settings")
      ctx.contentResolver.call(uri,"graphics327",key,Bundle().apply {
        if(fps!=null) putInt("fps",fps)
        if(scale!=null) putFloat("scale",scale)
      })?.getBoolean(SAVED)==true
    }.getOrDefault(false)
    internal fun saveAspect(context: Context, game: String, aspect: String): Boolean = runCatching {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val values = Bundle().apply { putString(ASPECT, aspect) }
      context.contentResolver.call(endpoint, SET_ASPECT, game, values)?.getBoolean(SAVED) == true
    }.getOrDefault(false)

    internal fun enableXboxWidescreen(context: Context, game: String): Boolean = runCatching {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      context.contentResolver.call(endpoint, ENABLE_XBOX_WIDESCREEN, game, null)?.getBoolean(SAVED) == true
    }.getOrDefault(false)

    internal fun savePicture(context: Context, game: String, contrast: Int, gamma: Int): Boolean {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val values = Bundle().apply {
        putInt(CONTRAST, contrast)
        putInt(GAMMA, gamma)
      }
      return runCatching { context.contentResolver.call(endpoint, SET_PICTURE, game, values)?.getBoolean(SAVED) }
        .onFailure { Log.w("hakuX-settings", "Could not store picture controls", it) }.getOrNull() == true
    }

    internal data class TouchSettings(
      val profile: TouchControlProfile,
      val racingGyro: Boolean,
      val racingSteering: RacingSteering,
      val racingBindings: RacingBindings,
    )

    internal fun touchSettings(context: Context, game: String): TouchSettings {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val result = runCatching { context.contentResolver.call(endpoint, GET_TOUCH_PROFILE, game, null) }
        .onFailure { Log.w("hakuX-settings", "Could not read the touch profile", it) }.getOrNull()
      if (result != null) {
        return TouchSettings(TouchControlProfile.forGame(game, result.getString(PROFILE)), result.getBoolean(RACING_GYRO),
          RacingSteering.fromId(result.getString(RACING_STEERING)),
          RacingBindings.fromStored(result.getString(RACING_BINDINGS)))
      }
      val overrides = GameOverrides(context, game)
      return TouchSettings(TouchControlProfile.forGame(game, overrides[GameSetting.TOUCH_PROFILE]), overrides.racingGyro,
        overrides.racingSteering, overrides.racingBindings)
    }

    internal fun saveTouchProfile(context: Context, game: String, profile: TouchControlProfile): Boolean {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val values = Bundle().apply { putString(PROFILE, profile.id) }
      return runCatching { context.contentResolver.call(endpoint, SET_TOUCH_PROFILE, game, values)?.getBoolean(SAVED) }
        .onFailure { Log.w("hakuX-settings", "Could not store the touch profile", it) }.getOrNull() == true
    }

    internal fun saveRacingGyro(context: Context, game: String, enabled: Boolean): Boolean {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val values = Bundle().apply { putBoolean(RACING_GYRO, enabled) }
      return runCatching { context.contentResolver.call(endpoint, SET_RACING_GYRO, game, values)?.getBoolean(SAVED) }
        .onFailure { Log.w("hakuX-settings", "Could not store racing gyroscope", it) }.getOrNull() == true
    }

    internal fun saveRacingSteering(context: Context, game: String, mode: RacingSteering): Boolean {
      val endpoint = Uri.parse("content://${context.packageName}.game-settings")
      val values = Bundle().apply { putString(RACING_STEERING, mode.id) }
      return runCatching { context.contentResolver.call(endpoint, SET_RACING_STEERING, game, values)?.getBoolean(SAVED) }
        .onFailure { Log.w("hakuX-settings", "Could not store racing steering", it) }.getOrNull() == true
    }
  }
}
