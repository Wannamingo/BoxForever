package com.rfandango.haku_x.data

import android.content.Context
import org.json.JSONObject

/** Portable, bounded settings only: no document permissions, drivers, cheats or user data. */
class SettingsProfileStore(private val context: Context) {
  private val app = AppPrefs(context)
  private val extras = ExperienceStore(context)
  fun export(game: String?): String {
    val run = RunSettings(app, game?.let { GameOverrides(context, it) })
    val core = JSONObject()
    for (field in GameSetting.entries) {
      if (game == null && (field == GameSetting.RAM_MB || field == GameSetting.READ_TIMING)) continue
      core.put(field.key, when (field) {
      GameSetting.UNCAPPED -> run.uncapped.toString()
      GameSetting.FPS_LIMIT -> run.frameRateLimit.toString()
      GameSetting.RENDER_SCALE -> RenderScale.format(run.renderScale)
      GameSetting.ASYNC_SHADERS -> run.asyncShaders.toString()
      GameSetting.PREBUILD_SHADERS -> run.prebuildShaders.toString()
      GameSetting.ASPECT -> run.aspectRatio
      GameSetting.HORPLUS -> run.horPlus.toString()
      GameSetting.FXAA -> run.fxaa.toString()
      GameSetting.UPSCALE -> run.upscaleFilter
      GameSetting.RAM_MB -> run.ramRequested
      GameSetting.READ_TIMING -> run.readTimingMode.id
      GameSetting.TOUCH_LIGHT_GUN -> run.touchLightGun.toString()
      GameSetting.TOUCH_PROFILE -> run.touchControlProfile.id
      GameSetting.RACING_GYRO -> run.racingGyro.toString()
      GameSetting.RACING_STEERING -> run.racingSteering.id
      GameSetting.RACING_BINDINGS -> run.racingBindings.encode()
      GameSetting.LANGUAGE -> run.language
      GameSetting.SCREEN_FORMAT -> run.screenFormat
      GameSetting.VIDEO_480P -> run.video480p.toString()
      GameSetting.VIDEO_720P -> run.video720p.toString()
      GameSetting.VIDEO_1080I -> run.video1080i.toString()
      GameSetting.PAL60 -> run.pal60.toString()
      GameSetting.VBLANK_50 -> run.vblank50.toString()
      GameSetting.VBLANK_60 -> run.vblank60.toString()
      GameSetting.AV_PACK -> run.avPack
      else -> run.picture(PictureControl.entries.first { it.setting == field }).toString()
      })
    }
    val options = JSONObject()
    val effective = extras.effective(game)
    ExperienceSetting.entries.forEach { options.put(it.key, effective[it]) }
    return JSONObject().put("format", "HakuX-Mali-profile").put("version", 2)
      .put("core", core).put("options", options).toString(2)
  }

  fun importProfile(text: String, game: String?) {
    require(text.length <= 65536)
    val json = JSONObject(text)
    val version = json.opt("version")
    require(json.optString("format") == "HakuX-Mali-profile" && (version == 1 || version == 2))
    val values = decodeCore(json.getJSONObject("core"), version as Int)
    val options = json.getJSONObject("options")
    for (field in ExperienceSetting.entries) if (options.has(field.key)) {
      val value = if (version == 2) options.opt(field.key) as? Int else options.getInt(field.key)
      require(value != null && field.accepts(value))
    }
    // Everything is validated before changing either store.
    if (game != null) {
      check(GameOverrides(context, game).replaceProfileFields(values))
    } else for ((field, value) in values) when (field) {
      GameSetting.UNCAPPED -> app.uncapped = value.toBoolean()
      GameSetting.FPS_LIMIT -> app.frameRateLimit = value.toInt()
      GameSetting.RENDER_SCALE -> app.renderScale = value.toFloat()
      GameSetting.ASYNC_SHADERS -> app.asyncShaders = value.toBoolean()
      GameSetting.PREBUILD_SHADERS -> app.prebuildShaders = value.toBoolean()
      GameSetting.ASPECT -> app.aspectRatio = value
      GameSetting.HORPLUS -> app.horPlus = value.toBoolean()
      GameSetting.FXAA -> app.fxaa = value.toBoolean()
      GameSetting.UPSCALE -> app.upscaleFilter = value
      GameSetting.RAM_MB, GameSetting.READ_TIMING, GameSetting.TOUCH_LIGHT_GUN, GameSetting.TOUCH_PROFILE,
      GameSetting.VBLANK_50, GameSetting.VBLANK_60,
      GameSetting.RACING_GYRO, GameSetting.RACING_STEERING, GameSetting.RACING_BINDINGS -> Unit
      GameSetting.LANGUAGE -> app.language = value
      GameSetting.SCREEN_FORMAT -> app.screenFormat = value
      GameSetting.VIDEO_480P -> app.video480p = value.toBoolean()
      GameSetting.VIDEO_720P -> app.video720p = value.toBoolean()
      GameSetting.VIDEO_1080I -> app.video1080i = value.toBoolean()
      GameSetting.PAL60 -> app.pal60 = value.toBoolean()
      GameSetting.AV_PACK -> app.avPack = value
      else -> app.setPicture(PictureControl.entries.first { it.setting == field }, value.toInt())
    }
    extras.importProfile(JSONObject().put("format", "HakuX-Mali-settings").put("version", 1)
      .put("options", options).toString(), game)
  }

  internal companion object {
    fun decodeCore(core: JSONObject, version: Int): Map<GameSetting, String> = buildMap {
      require(version in 1..2)
      for (field in GameSetting.entries) {
        if (!core.has(field.key)) continue
        val raw = when {
          version == 2 -> requireNotNull(core.opt(field.key) as? String)
          field == GameSetting.RAM_MB && core.opt(field.key) is Int -> core.getInt(field.key).toString()
          else -> core.getString(field.key)
        }
        if (version == 2 && raw == "auto" && (field == GameSetting.RAM_MB || field == GameSetting.READ_TIMING)) continue
        if (version == 2 && field == GameSetting.RAM_MB) require(raw == "64" || raw == "128")
        require(valid(field, raw))
        put(field, if (field == GameSetting.RENDER_SCALE) RenderScale.format(raw.toFloat()) else raw)
      }
    }

    fun valid(field: GameSetting, value: String): Boolean = when (field) {
      GameSetting.UNCAPPED, GameSetting.ASYNC_SHADERS, GameSetting.PREBUILD_SHADERS, GameSetting.FXAA, GameSetting.HORPLUS,
      GameSetting.VIDEO_480P, GameSetting.VIDEO_720P, GameSetting.VIDEO_1080I, GameSetting.PAL60,
      GameSetting.TOUCH_LIGHT_GUN, GameSetting.RACING_GYRO -> value in listOf("true", "false")
      GameSetting.FPS_LIMIT -> value.toIntOrNull()?.let { it in 0..240 } == true
      GameSetting.VBLANK_50, GameSetting.VBLANK_60 -> XboxVblank.parse(value) != null
      GameSetting.RENDER_SCALE -> RenderScale.parse(value) != null
      GameSetting.RAM_MB -> XboxMemory.parse(value) != null
      GameSetting.READ_TIMING -> value == "on" || value == "off"
      GameSetting.ASPECT -> value in AppPrefs.ASPECTS
      GameSetting.TOUCH_PROFILE -> TouchControlProfile.entries.any { it.id == value }
      GameSetting.RACING_STEERING -> RacingSteering.entries.any { it.id == value }
      GameSetting.RACING_BINDINGS -> RacingBindings.parse(value) != null
      GameSetting.UPSCALE -> value in listOf("bilinear", "sgsr", "fsr")
      GameSetting.LANGUAGE -> value == AppPrefs.LANG_AUTO || value in AppPrefs.XBOX_LANGUAGES
      GameSetting.SCREEN_FORMAT -> value in listOf("normal", "letterbox", "widescreen")
      GameSetting.AV_PACK -> value in listOf("hdtv", "standard", "svideo")
      else -> PictureControl.entries.first { it.setting == field }.let { c -> value.toIntOrNull()?.let { it in c.minimum..c.maximum } == true }
    }
  }
}
