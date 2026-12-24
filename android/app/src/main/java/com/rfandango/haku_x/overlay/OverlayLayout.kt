package com.rfandango.haku_x.overlay

import android.content.Context
import android.util.AtomicFile
import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.data.TouchControlProfile
import org.json.JSONObject
import java.io.File

/** How a control is drawn and how it takes touches. */
enum class ControlKind { FACE, GEM, PILL, STICK, DPAD, TRIGGER, CLICK, MENU, QUICK_STATE, VISIBILITY, MACRO, CUSTOM }

/** The on-screen controller's controls, laid out like the original Xbox controller (the "Duke"). */
enum class ControlId(val kind: ControlKind, val label: String, val title: String) {
  A(ControlKind.FACE, "A", "A button"),
  B(ControlKind.FACE, "B", "B button"),
  X(ControlKind.FACE, "X", "X button"),
  Y(ControlKind.FACE, "Y", "Y button"),
  WHITE(ControlKind.GEM, "", "White button"),
  BLACK(ControlKind.GEM, "", "Black button"),
  BACK(ControlKind.PILL, "BACK", "Back"),
  START(ControlKind.PILL, "START", "Start"),
  LEFT_TRIGGER(ControlKind.TRIGGER, "L", "Left trigger"),
  RIGHT_TRIGGER(ControlKind.TRIGGER, "R", "Right trigger"),
  LEFT_STICK(ControlKind.STICK, "", "Left stick"),
  RIGHT_STICK(ControlKind.STICK, "", "Right stick"),
  LEFT_STICK_CLICK(ControlKind.CLICK, "LS", "Left stick click"),
  RIGHT_STICK_CLICK(ControlKind.CLICK, "RS", "Right stick click"),
  DPAD(ControlKind.DPAD, "", "D-pad"),
  MENU(ControlKind.MENU, "", "Menu"),
  QUICK_SAVE(ControlKind.QUICK_STATE, "QS", "Quick save"),
  QUICK_LOAD(ControlKind.QUICK_STATE, "QL", "Quick load"),
  VISIBILITY(ControlKind.VISIBILITY, "", "Show/hide controls"),
  MACRO_1(ControlKind.MACRO, "", ""),
  MACRO_2(ControlKind.MACRO, "", ""),
  MACRO_3(ControlKind.MACRO, "", ""),
  MACRO_4(ControlKind.MACRO, "", ""),
  MACRO_5(ControlKind.MACRO, "", ""),
  MACRO_6(ControlKind.MACRO, "", ""),

  /** Switches swipe to look on and off while playing. */
  TOUCH_LOOK(ControlKind.CUSTOM, "T", "Touch look switch"),

  /** Custom buttons: each presses the one or two pad buttons it is mapped to (0 and 1 can be swiped from while held). */
  CUSTOM_0(ControlKind.CUSTOM, "0", "Custom button 0"),
  CUSTOM_1(ControlKind.CUSTOM, "1", "Custom button 1"),
  CUSTOM_2(ControlKind.CUSTOM, "2", "Custom button 2"),
}

/**
 * One control's place on screen, in pixels of the overlay; radius is its
 * size, opacity how much of the game it hides (0.1-1).
 */
class ControlSpec(
  val id: ControlId,
  var cx: Float,
  var cy: Float,
  var radius: Float,
  var visible: Boolean = true,
  var opacity: Float = OverlayStore.DEFAULT_OPACITY,
  var macroButtons: Set<Button> = emptySet(),
) {
  fun copy() = ControlSpec(id, cx, cy, radius, visible, opacity, macroButtons.toSet())
}

/** All controls. */
class OverlayLayout(
  val controls: MutableMap<ControlId, ControlSpec>,
  var toggleButtons: Set<Button> = emptySet(),
) {
  operator fun get(id: ControlId): ControlSpec = controls.getValue(id)
  fun copy() = OverlayLayout(controls.mapValuesTo(LinkedHashMap()) { it.value.copy() }, toggleButtons.toSet())
}

/**
 * The layout the user made, kept as a file in the app's storage so the
 * settings (main process) and the game (the core's process) read the same
 * one: positions as fractions of the overlay's width and height, sizes as
 * fractions of its height. Missing: the defaults for the screen at hand.
 */
object OverlayStore {
  internal const val CLASSIC_FILE = "overlay_layout.json"
  internal const val SHOOTER_FILE = "overlay_layout_shooter.json"
  internal const val RACING_FILE = "overlay_layout_racing.json"
  /** Half see-through: the game stays visible under the controls. */
  const val DEFAULT_OPACITY = 0.5f

  private fun fileName(profile: TouchControlProfile) = when (profile) {
    TouchControlProfile.CLASSIC -> CLASSIC_FILE
    TouchControlProfile.SHOOTER -> SHOOTER_FILE
    TouchControlProfile.RACING -> RACING_FILE
  }

  private fun file(context: Context, profile: TouchControlProfile, game: String?): File {
    val name = fileName(profile)
    if (game == null) return File(context.filesDir, name)
    val digest = java.security.MessageDigest.getInstance("SHA-256")
      .digest(game.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return File(context.filesDir, "${name.removeSuffix(".json")}_game_$digest.json")
  }

  private fun stored(context: Context, profile: TouchControlProfile, game: String?): AtomicFile? {
    val base = file(context, profile, game)
    return if (base.isFile || File(base.parentFile, base.name + ".bak").isFile) AtomicFile(base) else null
  }

  fun hasOwn(context: Context, profile: TouchControlProfile, game: String): Boolean =
    stored(context, profile, game) != null

  fun load(context: Context, w: Float, h: Float, profile: TouchControlProfile = TouchControlProfile.CLASSIC,
    game: String? = null): OverlayLayout {
    val candidates = listOfNotNull(game?.let { stored(context, profile, it) }, stored(context, profile, null))
    for (candidate in candidates) {
      try {
        val root = JSONObject(candidate.openRead().bufferedReader().use { it.readText() })
        if (root.has("controls")) return decode(root, w, h, profile)
      } catch (_: Exception) {
        // Fall back to the profile layout when the game's own file can't be used.
      }
    }
    return defaults(w, h, profile)
  }

  internal fun decode(root: JSONObject, w: Float, h: Float, profile: TouchControlProfile): OverlayLayout {
    val layout = defaults(w, h, profile)
    layout.toggleButtons = TouchMacros.decodeToggleButtons(root.optJSONArray("toggleButtons")).orEmpty()
    val controls = root.optJSONObject("controls") ?: return layout
    for (id in ControlId.entries) {
      val c = controls.optJSONObject(id.name) ?: continue
      val spec = if (id.kind == ControlKind.MACRO) {
        val buttons = TouchMacros.decode(c.optJSONArray("buttons")) ?: continue
        if (root.optInt("version") != 3) continue
        macroDefault(id, w, h, profile).also { it.macroButtons = buttons; layout.controls[id] = it }
      } else layout[id]
      spec.cx = (c.optDouble("x", (spec.cx / w).toDouble()).toFloat() * w).coerceIn(0f, w)
      spec.cy = (c.optDouble("y", (spec.cy / h).toDouble()).toFloat() * h).coerceIn(0f, h)
      spec.radius = (c.optDouble("r", (spec.radius / h).toDouble()).toFloat() * h).coerceIn(minRadius(h), maxRadius(h))
      spec.visible = id == ControlId.MENU || c.optBoolean("v", spec.visible)
      val defaultOpacity = if (id.kind == ControlKind.MACRO) spec.opacity else DEFAULT_OPACITY
      spec.opacity = c.optDouble("o", defaultOpacity.toDouble()).toFloat().coerceIn(MIN_OPACITY, 1f)
    }
    return layout
  }

  internal fun encode(layout: OverlayLayout, w: Float, h: Float): JSONObject {
    val controls = JSONObject()
    var hasMacros = false
    for ((id, spec) in layout.controls) {
      controls.put(id.name, JSONObject().apply {
        put("x", (spec.cx / w).toDouble())
        put("y", (spec.cy / h).toDouble())
        put("r", (spec.radius / h).toDouble())
        put("v", spec.visible)
        put("o", spec.opacity.toDouble())
        if (id.kind == ControlKind.MACRO) {
          require(TouchMacros.valid(spec.macroButtons))
          put("buttons", TouchMacros.encode(spec.macroButtons))
          hasMacros = true
        }
      })
    }
    return JSONObject().apply {
      put("version", if (hasMacros) 3 else 2)
      put("controls", controls)
      if (layout.toggleButtons.isNotEmpty()) put("toggleButtons", TouchMacros.encode(layout.toggleButtons))
    }
  }

  fun save(context: Context, layout: OverlayLayout, w: Float, h: Float, profile: TouchControlProfile = TouchControlProfile.CLASSIC, game: String? = null): Boolean {
    if (!w.isFinite() || !h.isFinite() || w <= 0 || h <= 0) return false
    if (layout.controls.values.any { !it.cx.isFinite() || !it.cy.isFinite() || !it.radius.isFinite() || !it.opacity.isFinite() }) return false
    val file = AtomicFile(file(context, profile, game))
    var stream: java.io.FileOutputStream? = null
    return try {
      val bytes = encode(layout, w, h).toString().toByteArray(Charsets.UTF_8)
      stream = file.startWrite()
      stream.write(bytes)
      file.finishWrite(stream)
      file.openRead().use { it.readBytes().contentEquals(bytes) }
    } catch (_: Exception) {
      file.failWrite(stream)
      false
    }
  }

  /** Back to the defaults (the file goes). */
  fun reset(context: Context, profile: TouchControlProfile = TouchControlProfile.CLASSIC, game: String? = null) {
    AtomicFile(file(context, profile, game)).delete()
  }

  const val MIN_OPACITY = 0f
  internal fun macroDefault(id: ControlId, w: Float, h: Float, profile: TouchControlProfile) =
    TouchMacros.defaultSpec(id, w, h, if (profile == TouchControlProfile.RACING) .85f else DEFAULT_OPACITY)

  fun minRadius(h: Float) = h * 0.025f
  fun maxRadius(h: Float) = h * 0.35f

  /**
   * The Duke's arrangement on a landscape screen: left stick up and left with
   * the D-pad below and inside it; the face buttons in two offset columns
   * (Y over X, B over A, the right column half a row lower) with white and
   * black above them; the right stick below and inside them; back, the jewel
   * (the menu) and start at the bottom centre; the triggers in the top corners.
   */
  fun defaults(w: Float, h: Float, profile: TouchControlProfile = TouchControlProfile.CLASSIC): OverlayLayout {
    val shooter = profile == TouchControlProfile.SHOOTER
    val racing = profile == TouchControlProfile.RACING
    val c = LinkedHashMap<ControlId, ControlSpec>()
    fun put(id: ControlId, x: Float, y: Float, r: Float, visible: Boolean = true) {
      c[id] = ControlSpec(id, x, y, r, visible)
    }
    val face = h * 0.072f
    val sx = face * 2.15f
    val sy = face * 2.3f
    val fx = w - h * 0.27f
    val fy = h * 0.47f
    put(ControlId.Y, fx - sx / 2, fy - sy * 0.75f, face)
    put(ControlId.X, fx - sx / 2, fy + sy * 0.25f, face)
    put(ControlId.B, fx + sx / 2, fy - sy * 0.25f, face)
    put(ControlId.A, fx + sx / 2, fy + sy * 0.75f, face)
    val gem = h * 0.05f
    put(ControlId.WHITE, fx - sx * 0.05f, fy - sy * 1.55f, gem)
    put(ControlId.BLACK, fx + sx * 0.95f, fy - sy * 1.15f, gem)

    put(ControlId.LEFT_STICK, h * 0.27f, h * 0.43f, h * 0.135f)
    put(ControlId.DPAD, h * 0.58f, h * 0.78f, h * 0.125f)
    put(ControlId.RIGHT_STICK, w - h * 0.58f, h * 0.78f, h * 0.125f, visible = profile == TouchControlProfile.CLASSIC)
    put(ControlId.LEFT_STICK_CLICK, h * 0.10f, h * 0.72f, h * 0.045f)
    put(ControlId.RIGHT_STICK_CLICK, w - h * 0.33f, h * 0.92f, h * 0.045f)

    val pill = h * 0.05f
    put(ControlId.MENU, w / 2, h * 0.86f, h * 0.06f)
    put(ControlId.BACK, w / 2 - h * 0.2f, h * 0.9f, pill)
    put(ControlId.START, w / 2 + h * 0.2f, h * 0.9f, pill)

    put(ControlId.LEFT_TRIGGER, h * 0.12f, h * 0.12f, h * 0.075f)
    if (racing) {
      put(ControlId.LEFT_STICK, h * .278f, h * .83f, h * .247f)
      put(ControlId.DPAD, h * .10f, h * .15f, h * .06f)
      put(ControlId.X, w - h * .407f, h * .106f, h * .086f)
      put(ControlId.Y, w - h * .145f, h * .106f, h * .086f)
      put(ControlId.B, w - h * .657f, h * .857f, h * .082f)
      put(ControlId.A, w - h * .366f, h * .582f, h * .090f)
      c.getValue(ControlId.WHITE).visible = false
      c.getValue(ControlId.BLACK).visible = false
      c.getValue(ControlId.LEFT_STICK_CLICK).visible = false
      c.getValue(ControlId.RIGHT_STICK_CLICK).visible = false
      val pauseX = w * .465f
      put(ControlId.MENU, pauseX, h * .074f, h * .040f)
      put(ControlId.BACK, pauseX - h * .135f, h * .074f, h * .045f)
      put(ControlId.START, pauseX + h * .135f, h * .074f, h * .045f)
      put(ControlId.LEFT_TRIGGER, w - h * .426f, h * .83f, h * .114f)
      put(ControlId.RIGHT_TRIGGER, w - h * .161f, h * .813f, h * .126f)
      for (spec in c.values) spec.opacity = .85f
    } else if (shooter) {
      put(ControlId.RIGHT_TRIGGER, w - h * 0.28f, h * 0.76f, h * 0.085f)
    } else {
      put(ControlId.RIGHT_TRIGGER, w - h * 0.12f, h * 0.12f, h * 0.075f)
    }
    put(ControlId.QUICK_SAVE, w / 2 - h * 0.105f, h * 0.61f, pill, visible = false)
    put(ControlId.QUICK_LOAD, w / 2 + h * 0.105f, h * 0.61f, pill, visible = false)
    put(ControlId.VISIBILITY, w / 2, h * 0.13f, h * 0.05f, visible = false)

    // the custom buttons: a row across the top centre, clear of the triggers; hidden until the
    // controls editor shows them, as the other optional buttons are
    val custom = h * 0.045f
    put(ControlId.TOUCH_LOOK, w / 2 - h * 0.30f, h * 0.11f, custom, visible = false)
    put(ControlId.CUSTOM_0, w / 2 - h * 0.10f, h * 0.11f, custom, visible = false)
    put(ControlId.CUSTOM_1, w / 2 + h * 0.10f, h * 0.11f, custom, visible = false)
    put(ControlId.CUSTOM_2, w / 2 + h * 0.30f, h * 0.11f, custom, visible = false)
    return OverlayLayout(c)
  }
}
