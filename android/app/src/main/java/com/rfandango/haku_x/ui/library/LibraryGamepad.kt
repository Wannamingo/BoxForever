package com.rfandango.haku_x.ui.library

import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.Binding
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.XInput
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A trigger may report a key, an axis, or both for a single physical press. */
internal class LibraryTrigger {
  private var key = false
  private var keyDownTime = 0L
  private var axis = false
  val pressed: Boolean get() = key || axis

  fun key(down: Boolean, downTime: Long = 0L): Boolean {
    val wasPressed = pressed
    // A modal window may receive the old key-up. A new Android press has a new down time.
    val freshKey = down && key && !axis && keyDownTime != 0L && downTime != 0L && keyDownTime != downTime
    key = down
    keyDownTime = if (down) downTime else 0L
    return key && (!wasPressed || freshKey)
  }

  fun axis(value: Float): Boolean {
    val wasPressed = pressed
    axis = value >= if (axis) .40f else .60f
    return !wasPressed && axis
  }
}

internal class LibraryLetters(titles: List<String>) {
  private val letters = titles.map { title ->
    val head = Normalizer.normalize(title.trimStart(), Normalizer.Form.NFC).codePoints().findFirst()
    if (head.isPresent && Character.isLetter(head.asInt)) {
      String(Character.toChars(head.asInt)).uppercase(Locale.ROOT)
    } else "#"
  }
  private val firstItems = letters.withIndex().distinctBy { it.value }
  private val groups = firstItems.mapIndexed { index, item -> item.value to index }.toMap()

  fun step(from: Int?, direction: Int): Pair<String, Int>? {
    val group = from?.let { letters.getOrNull(it) }?.let(groups::get)
    val next = if (group == null) {
      if (direction > 0) 0 else firstItems.lastIndex
    } else group + direction
    return firstItems.getOrNull(next)?.let { it.value to it.index }
  }
}

internal class LibraryGamepad(private val scope: CoroutineScope) {
  private class Device(val device: InputDevice) {
    private val bindings = Controllers.defaults(device).bind
    val left = LibraryTrigger()
    val right = LibraryTrigger()

    fun axis(input: XInput): Int? = bindings[input]?.filterIsInstance<Binding.Axis>()?.firstOrNull()?.axis
    val horizontal = axis(XInput.RS_X)
    val vertical = axis(XInput.RS_Y)
    val leftAxis = axis(XInput.LT)
    val rightAxis = axis(XInput.RT)
  }

  internal class LetterHint(val text: String)

  private val devices = mutableMapOf<Int, Device>()
  private val keys = GridKeySessions()
  private var stickDevice = -1
  private var repeatingTrigger: LibraryTrigger? = null
  private var letterRepeat: Job? = null
  var connected by mutableStateOf(false)
    private set
  var enabled = false
  var horizontal = false
  class GridInput(
    val move: (GridStep) -> Boolean,
    val bind: (Boolean) -> ((Boolean) -> Unit)?,
    val stick: (Boolean) -> Unit,
    val cancel: () -> Unit,
    val owns: () -> Boolean,
  )

  var grid: GridInput? = null
  var toolbarFocused = false
    set(value) {
      field = value
      if (value && grid != null) cancelGrid()
    }

  fun cancelGrid() {
    keys.stopRepeat()
    cancelLetterRepeat()
    stopStick()
    grid?.cancel?.invoke()
  }
  var onLetter: ((Int) -> Boolean)? = null
    set(value) {
      if (field !== value) cancelLetterRepeat()
      field = value
    }
  var axis by mutableFloatStateOf(0f)
    private set
  var hint by mutableStateOf<LetterHint?>(null)
    private set

  fun showLetter(letter: String) { hint = LetterHint(letter) }
  fun clearHint() { hint = null }

  fun refreshControllers() {
    connected = Controllers.connected().isNotEmpty()
    if (!connected) {
      devices.clear()
      reset()
    }
  }

  fun stopStick() {
    stickDevice = -1
    axis = 0f
  }

  fun removeDevice(id: Int) {
    devices.remove(id)?.let { pad ->
      if (repeatingTrigger === pad.left || repeatingTrigger === pad.right) cancelLetterRepeat()
    }
    keys.clear(id)
    if (id == stickDevice && axis != 0f) {
      stopStick()
      grid?.stick?.invoke(false)
    } else grid?.cancel?.invoke()
  }

  fun reset() {
    // Keep the physical trigger state across group changes and modal windows.
    cancelLetterRepeat()
    keys.clear()
    stopStick()
    grid?.cancel?.invoke()
    clearHint()
  }

  fun cancelLetterRepeat() {
    letterRepeat?.cancel()
    letterRepeat = null
    repeatingTrigger = null
  }

  fun dispatch(event: InputEvent, controlsAvailable: Boolean): Boolean {
    val active = enabled && controlsAvailable
    return when (event) {
      is KeyEvent -> key(event, active).also { consumed ->
        gridTrace { "device=${event.deviceId} source=${event.source} code=${event.keyCode} action=${event.action} " +
          "repeat=${event.repeatCount} down=${event.downTime} time=${event.eventTime} consumed=$consumed axis=$axis" }
      }
      is MotionEvent -> {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) motion(event, active)
        // Android still synthesizes navigation events from the left stick and hat.
        false
      }
      else -> false
    }
  }

  private fun key(event: KeyEvent, active: Boolean): Boolean {
    val code = event.keyCode
    val step = when (code) {
      KeyEvent.KEYCODE_DPAD_UP -> GridStep.UP
      KeyEvent.KEYCODE_DPAD_DOWN -> GridStep.DOWN
      KeyEvent.KEYCODE_DPAD_LEFT -> GridStep.LEFT
      KeyEvent.KEYCODE_DPAD_RIGHT -> GridStep.RIGHT
      else -> null
    }
    val details = code == KeyEvent.KEYCODE_BUTTON_Y || code == KeyEvent.KEYCODE_MENU
    val confirm = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_DPAD_CENTER ||
      code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
    if (step != null || confirm || details) {
      val owner = grid
      val owned = active && owner?.owns?.invoke() == true
      val repeat = event.repeatCount != 0
      if (event.action == KeyEvent.ACTION_UP || event.isCanceled) {
        val cancel = event.isCanceled && keys.matches(event.deviceId, code, event.downTime)
        val handled = keys.up(event.deviceId, code, event.downTime, event.isCanceled || !active || axis != 0f)
        if (cancel) owner?.cancel?.invoke()
        return handled || (owned && step == null)
      }
      if (!active || event.action != KeyEvent.ACTION_DOWN) return false
      if (step != null) {
        return keys.move(event.deviceId, code, event.downTime, event.eventTime, repeat) {
          owner?.move?.invoke(step) == true
        } || (repeat && owned)
      }
      if (!owned && (axis == 0f || !confirm)) return false
      return keys.action(event.deviceId, code, event.downTime, repeat) {
        if (axis != 0f) ({ _: Boolean -> }) else owner?.bind?.invoke(details)?.also {
          if (confirm) {
            // Mirror combinedClickable's hold-for-details even if the target is still scrolling.
            val device = event.deviceId
            val down = event.downTime
            scope.launch {
              delay(ViewConfiguration.getLongPressTimeout().toLong())
              keys.longPress(device, code, down)
            }
          }
        }
      } || owned
    }
    val direction = when (event.keyCode) {
      KeyEvent.KEYCODE_BUTTON_L2 -> -1
      KeyEvent.KEYCODE_BUTTON_R2 -> 1
      else -> return false
    }
    val device = event.device ?: return false
    val pad = devices.getOrPut(device.id) { Device(device) }
    val trigger = if (direction < 0) pad.left else pad.right
    val pressed = trigger.key(event.action == KeyEvent.ACTION_DOWN && !event.isCanceled, event.downTime)
    updateLetterTrigger(trigger, direction, active && pressed && event.repeatCount == 0)
    return active && onLetter != null
  }

  private fun motion(event: MotionEvent, active: Boolean) {
    val device = event.device ?: return
    val pad = devices.getOrPut(device.id) { Device(device) }
    val stickAxis = if (horizontal) pad.horizontal else pad.vertical
    if (active && stickAxis != null && !(grid != null && toolbarFocused)) {
      val value = event.getAxisValue(stickAxis)
      val deadZone = maxOf(.20f, device.getMotionRange(stickAxis)?.flat ?: 0f).coerceAtMost(.95f)
      val strength = ((abs(value) - deadZone) / (1f - deadZone)).coerceIn(0f, 1f) * value.sign
      if (strength != 0f || device.id == stickDevice) {
        val wasActive = axis != 0f
        stickDevice = if (strength != 0f) device.id else -1
        axis = strength
        if (wasActive != (strength != 0f)) {
          keys.stopRepeat()
          if (strength != 0f) cancelLetterRepeat()
          grid?.stick?.invoke(strength != 0f)
        }
      }
    }
    pad.leftAxis?.let {
      val pressed = pad.left.axis(event.getAxisValue(it))
      updateLetterTrigger(pad.left, -1, active && pressed)
    }
    pad.rightAxis?.let {
      val pressed = pad.right.axis(event.getAxisValue(it))
      updateLetterTrigger(pad.right, 1, active && pressed)
    }
  }

  private fun updateLetterTrigger(trigger: LibraryTrigger, direction: Int, start: Boolean) {
    if (!trigger.pressed && repeatingTrigger === trigger) cancelLetterRepeat()
    val step = onLetter ?: return
    if (!start || (grid != null && toolbarFocused)) return
    keys.stopRepeat()
    cancelLetterRepeat()
    if (!step(direction)) return
    repeatingTrigger = trigger
    letterRepeat = scope.launch {
      delay(350)
      while (enabled && trigger.pressed && onLetter === step && step(direction)) delay(130)
    }
  }
}

@Composable
internal fun LibraryLetterNavigation(
  gamepad: LibraryGamepad,
  games: List<Game>,
  enabled: Boolean,
  current: () -> Int?,
  jump: (Int) -> Unit,
) {
  val letters = remember(games, enabled) { if (enabled) LibraryLetters(games.map { it.title }) else null }
  val input = LocalInputModeManager.current
  val move by rememberUpdatedState<(Int) -> Boolean> move@ { direction ->
    val (letter, index) = letters?.step(current(), direction) ?: return@move false
    input.requestInputMode(InputMode.Keyboard)
    gamepad.stopStick()
    jump(index)
    gamepad.showLetter(letter)
    true
  }
  val available = enabled && games.isNotEmpty()
  DisposableEffect(gamepad, available) {
    val action: ((Int) -> Boolean)? = if (available) { direction -> move(direction) } else null
    gamepad.onLetter = action
    onDispose { if (gamepad.onLetter === action) gamepad.onLetter = null }
  }
}

/** The carousel and details pager advance by items, with a shorter interval at greater deflection. */
@Composable
internal fun LibraryStickSteps(gamepad: LibraryGamepad, enabled: Boolean, move: (Int) -> Unit) {
  val input = LocalInputModeManager.current
  val action by rememberUpdatedState(move)
  val direction = gamepad.axis.sign.toInt()
  LaunchedEffect(gamepad, enabled, direction) {
    if (!enabled || direction == 0) return@LaunchedEffect
    input.requestInputMode(InputMode.Keyboard)
    while (gamepad.axis.sign.toInt() == direction) {
      action(direction)
      delay((380L - 260L * abs(gamepad.axis)).toLong())
    }
  }
}

@Composable
internal fun LibraryLetterHint(gamepad: LibraryGamepad, modifier: Modifier = Modifier) {
  val hint = gamepad.hint ?: return
  LaunchedEffect(hint) {
    delay(850)
    if (gamepad.hint === hint) gamepad.clearHint()
  }
  val colors = MaterialTheme.colorScheme
  Surface(modifier.semantics { liveRegion = LiveRegionMode.Polite },
    shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHighest, contentColor = colors.onSurface) {
    Text(hint.text, Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
      style = MaterialTheme.typography.displaySmall)
  }
}
