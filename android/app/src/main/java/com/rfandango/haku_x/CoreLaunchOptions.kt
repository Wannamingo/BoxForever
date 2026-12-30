package com.rfandango.haku_x

import android.content.Context
import com.rfandango.haku_x.data.*
import java.util.TimeZone

/** Compose launch arguments without retaining the Activity or calling SDL. */
internal object CoreLaunchOptions {
  fun append(args: MutableList<String>, context:Context, key:String, discArg:String,
      settings:RunSettings, extra:ExperienceOptions, automatic:GraphicsOptions?,
      experienceStore:ExperienceStore, trial:Boolean):Boolean {
    args += PostShaders.argument(extra)
    if (BuildConfig.SLANG_PRESETS) {
      SlangPresets(context).find(experienceStore.slangPreset(key))?.let { args += "slang=${it.file.path}" }
    }
    args += extra.audioArgument()
    args += extra.framingArgument()
    args += "anisotropy=${extra[ExperienceSetting.ANISOTROPY]}"
    args += "movie=${extra[ExperienceSetting.MOVIE_ASPECT]}"
    args += if(trial) "dynamic=0" else extra.dynamicArgument()
    /* Every frame presented at once, no vblank wait: on by default. */
    if (settings.uncapped) {
      args += "uncap"
    }
    /* The HLE GPU's render scale, 1-4x the title's resolution. */
    args += "scale=${RenderScale.format(automatic?.scale ?: settings.renderScale)}"
    // Titles using the console's widescreen or letterbox mode render for that
    // mode themselves. Hor+ is for a title running with normal Xbox video.
    val horPlus = settings.horPlusActive && discArg.isNotBlank()
    args += "aspect=${settings.aspectRatio}"
    if (horPlus) args += "horplus=1"
    /* Anti-aliasing: FXAA over each frame, and how a picture smaller than
     * the screen is scaled up (a larger one is averaged down). */
    args += "fxaa=${if (automatic?.fxaa ?: settings.fxaa) 1 else 0}"
    args += "upscale=${automatic?.upscale ?: settings.upscaleFilter}"
    args += "picture=" + PictureControl.entries.joinToString(",") { settings.picture(it).toString() }
    /* The console's video settings (widescreen, 480p/720p/1080i, the cable)
     * and its language. */
    args += "video=%x".format(settings.videoFlags())
    args += "vblank50=${settings.vblank50}"
    args += "vblank60=${settings.vblank60}"
    args += "avpack=${settings.avPack}"
    args += "lang=${settings.xboxLanguage()}"
    /* The console's clock (the phone's time, or as set in the settings) and
     * the phone's time zone. */
    AppPrefs(context).clockOffset?.let { args += "clock=$it" }
    args += "tz=${TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000}"
    /* Shaders compiled off the render thread (draws needing one skipped
     * meanwhile), and the ones cached built before the game starts. */
    args += "asyncpipe=${if (settings.asyncShaders) 1 else 0}"
    args += "prebuild=${if (settings.prebuildShaders) 1 else 0}"
    return horPlus
  }
}
