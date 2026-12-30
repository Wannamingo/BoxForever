package com.rfandango.haku_x.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Read on resume, not per frame: SharedPreferences are cached separately by the native process. */
class HudPreferences(context: Context) {
  private val file = AtomicFile(File(context.filesDir, "hud-settings.json"))

  fun read(defaultVisible: Boolean = true): HudOptions = runCatching {
    val json = file.openRead().bufferedReader().use { JSONObject(it.readText()) }
    HudOptions(
      preset = json.optInt("preset").coerceIn(0,4),
      interval = json.optInt("interval",500).coerceIn(250,2000),
      graph = json.optBoolean("graph"), drag = json.optBoolean("drag"),
      automaticColor = json.optBoolean("autoColor",true), load = json.optBoolean("load"),
      enabled = json.optBoolean("enabled", defaultVisible),
      textSize = json.optInt("size", 11),
      position = runCatching { HudPosition.valueOf(json.optString("position")) }.getOrDefault(HudPosition.TOP_LEFT),
      background = json.optInt("background", 40),
      cpu = json.optBoolean("cpu", true), gpu = json.optBoolean("gpu", true), battery = json.optBoolean("battery", true),
      speed = json.optBoolean("speed", true),
      guestFps = json.optBoolean("guest_fps", true),
      queuedFps = json.optBoolean("queued_fps", true),
      displayedFps = json.optBoolean("displayed_fps", true),
      hitchMarker = json.optBoolean("hitch_marker", true),
      colorMetrics = json.optBoolean("color_metrics", true),
    ).sanitized()
  }.getOrDefault(HudOptions(enabled = defaultVisible))

  fun write(value: HudOptions) {
    val options = value.sanitized()
    val json = JSONObject().put("preset",options.preset).put("interval",options.interval)
      .put("autoColor",options.automaticColor).put("graph",options.graph).put("drag",options.drag)
      .put("load",options.load).put("enabled", options.enabled).put("size", options.textSize)
      .put("position", options.position.name).put("background", options.background)
      .put("cpu", options.cpu).put("gpu", options.gpu).put("battery", options.battery)
      .put("speed", options.speed)
      .put("guest_fps", options.guestFps).put("queued_fps", options.queuedFps).put("displayed_fps", options.displayedFps)
      .put("hitch_marker", options.hitchMarker).put("color_metrics", options.colorMetrics)
    val output = file.startWrite()
    try { output.write(json.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
    catch (e: Exception) { file.failWrite(output); throw e }
  }
}
