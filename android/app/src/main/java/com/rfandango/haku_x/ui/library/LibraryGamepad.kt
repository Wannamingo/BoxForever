package com.rfandango.haku_x.ui.library

import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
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
  private val blockedKeys = mutableSetOf<Pair<Int, Int>>()
  private var stickDevice = -1
  private var repeatingTrigger: LibraryTrigger? = null
  private var letterRepeat: Job? = null
  var connected by mutableStateOf(false)
    private set
  var enabled = false
  var horizontal = false
  var onVerticalMove: ((Int) -> Boolean)? = null
  var onLetter: ((Int) -> Boolean)? = null
    set(value) {
      if (field !== value) cancelLetterRepeat()
      field = value
    }
  var axis by mutableFloatStateOf(0f)
    private set
  var focusPending = false
  var confirmMoving: (() -> (() -> Unit)?)? = null
    set(value) {
      if (value == null) movingKeys.clear()
      field = value
    }
  private val movingKeys = mutableMapOf<Pair<Int, Int>, () -> Unit>()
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
    blockedKeys.removeAll { it.first == id }
    movingKeys.keys.removeAll { it.first == id }
    if (id == stickDevice) stopStick()
  }

  fun reset() {
    // Keep the physical trigger state across group changes and modal windows.
    cancelLetterRepeat()
    blockedKeys.clear()
    movingKeys.clear()
    stopStick()
    focusPending = false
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
      is KeyEvent -> key(event, active)
      is MotionEvent -> {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) motion(event, active)
        // Android still synthesizes navigation events from the left stick and hat.
        false
      }
      else -> false
    }
  }

  private fun key(event: KeyEvent, active: Boolean): Boolean {
    val vertical = when (event.keyCode) {
      KeyEvent.KEYCODE_DPAD_UP -> -1
      KeyEvent.KEYCODE_DPAD_DOWN -> 1
      else -> 0
    }
    if (vertical != 0) {
      val key = event.deviceId to event.keyCode
      if (event.action == KeyEvent.ACTION_UP) return blockedKeys.remove(key)
      if (active && event.action == KeyEvent.ACTION_DOWN && !event.isCanceled && onVerticalMove?.invoke(vertical) == true) {
        blockedKeys.add(key)
        return true
      }
      return false
    }
    when (event.keyCode) {
      KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
        val key = event.deviceId to event.keyCode
        if (!active) {
          if (event.action == KeyEvent.ACTION_UP) {
            blockedKeys.remove(key)
            movingKeys.remove(key)
          }
          return false
        }
        if (event.action == KeyEvent.ACTION_DOWN && (axis != 0f || focusPending)) {
          blockedKeys.add(key)
          if (axis == 0f && event.repeatCount == 0) confirmMoving?.invoke()?.let { movingKeys[key] = it }
        }
        if (event.action == KeyEvent.ACTION_UP) {
          val confirm = movingKeys.remove(key)
          if (!event.isCanceled && axis == 0f) confirm?.invoke()
        }
        return if (event.action == KeyEvent.ACTION_UP) blockedKeys.remove(key) || axis != 0f || focusPending
        else key in blockedKeys
      }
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
    if (active && stickAxis != null) {
      val value = event.getAxisValue(stickAxis)
      val deadZone = maxOf(.20f, device.getMotionRange(stickAxis)?.flat ?: 0f).coerceAtMost(.95f)
      val strength = ((abs(value) - deadZone) / (1f - deadZone)).coerceIn(0f, 1f) * value.sign
      if (strength != 0f || device.id == stickDevice) {
        stickDevice = device.id
        axis = strength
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
    if (!start) return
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
