package com.rfandango.haku_x.data

/** Output/input conveniences; defaults preserve the existing emulator behaviour. */
enum class ExperienceSetting(val key: String, val default: Int, val minimum: Int, val maximum: Int) {
  AUTO_PERFORMANCE("auto_performance", 0, 0, 1),
  ANISOTROPY("anisotropy", 0, 0, 16),
  DYNAMIC("dynamic_resolution",0,0,1), DYNAMIC_MIN("dynamic_min",1,1,3),
  DYNAMIC_MAX("dynamic_max",2,1,3), DYNAMIC_TARGET("dynamic_target",60,30,120),
  VOLUME("volume", 100, 0, 100), MUTE("mute", 0, 0, 1),
  AUDIO_BUFFER("audio_buffer", 1, 0, 2), HRTF("hrtf", 1, 0, 1),
  CROP_LEFT("crop_left", 0, 0, 15), CROP_RIGHT("crop_right", 0, 0, 15),
  CROP_TOP("crop_top", 0, 0, 15), CROP_BOTTOM("crop_bottom", 0, 0, 15),
  ZOOM("zoom", 100, 100, 200), SHIFT_X("shift_x", 0, -20, 20), SHIFT_Y("shift_y", 0, -20, 20),
  MOVIE_ASPECT("movie_aspect",0,0,3),
  HUD_REFERENCE_FPS("hud_reference_fps", 0, 0, 120),
  POST_SHADER("post_shader", 0, 0, 5),
  POST_MASK("post_mask", -1, -1, 5),
  POST_MASK_SIZE("post_mask_size", 0, 0, 8),
  POST_MASK_STRENGTH("post_mask_strength", -1, -1, 100),
  POST_SCANLINES("post_scanlines", -1, -1, 80),
  POST_GLOW("post_glow", -1, -1, 30),
  POST_BLUR("post_blur", -1, -1, 100),
  POST_CURVATURE("post_curvature", -1, -1, 30),
  VHS_COLOR_BLEED("vhs_color_bleed", -1, -1, 100),
  VHS_LINE_JITTER("vhs_line_jitter", -1, -1, 100),
  VHS_TAPE_NOISE("vhs_tape_noise", -1, -1, 100),
  REFRESH_RATE("refresh_rate", 0, 0, 240), AUTO_SAVE("auto_save", 0, 0, 1),
  OFFER_RESUME("offer_resume", 0, 0, 1), THERMAL_WARNING("thermal_warning", 0, 0, 1),
  SOC_WARNING("soc_warning", 90, 60, 110), BATTERY_WARNING("battery_warning", 45, 35, 55);

  fun sanitize(value: Int) = if((this==ANISOTROPY && value !in listOf(0,2,4,8,16)) ||
    (this==DYNAMIC_TARGET && value !in listOf(30,60,90,120)) ||
    (this==HUD_REFERENCE_FPS && value !in EmulationSpeed.referenceRates)) default else value.coerceIn(minimum, maximum)
  fun accepts(value:Int)=value in minimum..maximum && sanitize(value)==value
}

data class ExperienceOptions(val values: Map<ExperienceSetting, Int> = emptyMap()) {
  operator fun get(setting: ExperienceSetting):Int {
    val value=setting.sanitize(values[setting] ?: setting.default)
    if (setting == ExperienceSetting.DYNAMIC_MAX) {
      val min = get(ExperienceSetting.DYNAMIC_MIN)
      if (RenderScale.dynamicSteps(value) < RenderScale.dynamicSteps(min)) return min
    }
    return value
  }
  fun enabled(setting: ExperienceSetting) = get(setting) != 0
  fun dynamicArgument(): String {
    if (!enabled(ExperienceSetting.DYNAMIC)) return "dynamic=0"
    val min = RenderScale.format(RenderScale.dynamicScale(get(ExperienceSetting.DYNAMIC_MIN)))
    val max = RenderScale.format(RenderScale.dynamicScale(get(ExperienceSetting.DYNAMIC_MAX)))
    return "dynamic=$min,$max,${get(ExperienceSetting.DYNAMIC_TARGET)}"
  }
  fun audioArgument() = "audio=${get(ExperienceSetting.VOLUME)},${get(ExperienceSetting.MUTE)},${get(ExperienceSetting.AUDIO_BUFFER)},${get(ExperienceSetting.HRTF)}"
  fun framingArgument() = "framing=" + listOf(ExperienceSetting.CROP_LEFT, ExperienceSetting.CROP_RIGHT,
    ExperienceSetting.CROP_TOP, ExperienceSetting.CROP_BOTTOM, ExperienceSetting.ZOOM,
    ExperienceSetting.SHIFT_X, ExperienceSetting.SHIFT_Y).joinToString(",") { get(it).toString() }
}

/** Pure transforms are shared by controller profiles and their tests. */
object StickTransform {
  /** Radial dead zone, then the Xbox's square range (xbased), before gain/inversion. */
  fun pair(x: Float, y: Float, deadzone: Float, sensitivity: Float = 1f,
           range: Float = 1f, square: Boolean = true, invertX: Boolean = false,
           invertY: Boolean = false): Pair<Float, Float> {
    if (!x.isFinite() || !y.isFinite()) return 0f to 0f
    val dz = deadzone.takeIf { it.isFinite() }?.coerceIn(0f, .95f) ?: 0f
    val m = kotlin.math.sqrt(x*x + y*y)
    if (m <= dz || m == 0f) return 0f to 0f
    val gain = (sensitivity.takeIf { it.isFinite() }?.coerceIn(.25f, 2f) ?: 1f) *
      (range.takeIf { it.isFinite() }?.coerceIn(.5f, 1.5f) ?: 1f)
    val radial = ((m.coerceAtMost(1f) - dz) / (1f - dz)).coerceIn(0f, 1f)
    val edge = if (square) maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) else m
    val ox = (x / edge * radial * gain).coerceIn(-1f, 1f)
    val oy = (y / edge * radial * gain).coerceIn(-1f, 1f)
    return (if (invertX) -ox else ox) to (if (invertY) -oy else oy)
  }

  fun apply(value: Float, deadzone: Float, sensitivity: Float = 1f, invert: Boolean = false): Float {
    if (!value.isFinite()) return 0f
    val dz = deadzone.takeIf { it.isFinite() }?.coerceIn(0f, .95f) ?: 0f
    val gain = sensitivity.takeIf { it.isFinite() }?.coerceIn(.25f, 2f) ?: 1f
    val m = kotlin.math.abs(value)
    val result = if (m <= dz) 0f else kotlin.math.sign(value) * (m - dz) / (1f - dz) * gain
    return (if (invert) -result else result).coerceIn(-1f, 1f)
  }
}

enum class HotkeyAction { MENU, SCREENSHOT, QUICK_SAVE, QUICK_LOAD, SAVE_MENU, LOAD_MENU, MOVIE_ASPECT, SAVE_VIDEO_REPLAY, LOUPE }

/** Select is deferred until we know whether the press is a shortcut or Xbox Back. */
class HotkeyGate {
  data class Result(val consume: Boolean, val action: HotkeyAction? = null,
    val flushModifier: Boolean = false, val loupeHeld: Boolean? = null)
  private var modifierDown = false
  private var modifierForwarded = false
  private var used = false
  private var loupeKey: Int? = null
  private val consumed = mutableSetOf<Int>()
  private val actions = mutableMapOf<Int, HotkeyAction>()

  fun event(code: Int, down: Boolean, repeat: Boolean, bindings: Map<HotkeyAction, Int>): Result {
    if (code in consumed) {
      if (down) return Result(true)
      consumed.remove(code)
      if (loupeKey == code) {
        loupeKey = null
        return Result(true, loupeHeld = false)
      }
      return Result(true, actions.remove(code))
    }
    if (code == MODIFIER) {
      if (down) {
        if (!modifierDown || !repeat) { modifierDown = true; modifierForwarded = false; used = false }
        return Result(!modifierForwarded)
      }
      val flush = modifierDown && !used && !modifierForwarded
      val consume = !modifierForwarded && !flush
      modifierDown = false
      val stopLoupe = loupeKey != null
      loupeKey = null
      return Result(consume, flushModifier = flush, loupeHeld = if (stopLoupe) false else null)
    }
    if (modifierDown && down) {
      val action = bindings.entries.firstOrNull { it.value == code && code != 0 }?.key
      if (action != null && !modifierForwarded && (action != HotkeyAction.LOUPE || !repeat)) {
        consumed += code; used = true
        if (action == HotkeyAction.LOUPE) {
          loupeKey = code
          return Result(true, loupeHeld = true)
        }
        if (!repeat) actions[code] = action
        return Result(true)
      }
      if (!modifierForwarded && !used) {
        modifierForwarded = true
        return Result(false, flushModifier = true)
      }
    }
    return Result(false)
  }

  fun clear() { modifierDown = false; modifierForwarded = false; used = false; loupeKey = null; consumed.clear(); actions.clear() }
  companion object { const val MODIFIER = 109 /* KEYCODE_BUTTON_SELECT */ }
}
