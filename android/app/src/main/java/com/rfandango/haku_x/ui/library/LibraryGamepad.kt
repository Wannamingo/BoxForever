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
import kotlinx.coroutines.delay

/** A trigger may report a key, an axis, or both for a single physical press. */
internal class LibraryTrigger {
  private var key = false
  private var axis = false

  fun key(down: Boolean): Boolean {
    val wasPressed = key || axis
    key = down
    return !wasPressed && key
  }

  fun axis(value: Float): Boolean {
    val wasPressed = key || axis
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

internal class LibraryGamepad {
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
  var connected by mutableStateOf(false)
    private set
  var enabled = false
  var horizontal = false
  var onLetter: ((Int) -> Unit)? = null
  var axis by mutableFloatStateOf(0f)
    private set
  var focusPending = false
  var hint by mutableStateOf<LetterHint?>(null)
    private set

  fun showLetter(letter: String) { hint = LetterHint(letter) }
  fun clearHint() { hint = null }

  fun refreshControllers() {
    connected = Controllers.connected().isNotEmpty()
    if (!connected) reset()
  }

  fun stopStick() {
    stickDevice = -1
    axis = 0f
  }

  fun removeDevice(id: Int) {
    devices.remove(id)
    blockedKeys.removeAll { it.first == id }
    if (id == stickDevice) stopStick()
  }

  fun reset() {
    devices.clear()
    blockedKeys.clear()
    stopStick()
    focusPending = false
    clearHint()
  }

  fun dispatch(event: InputEvent): Boolean {
    if (!enabled) return false
    return when (event) {
      is KeyEvent -> key(event)
      is MotionEvent -> {
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) motion(event)
        // Android still synthesizes navigation events from the left stick and hat.
        false
      }
      else -> false
    }
  }

  private fun key(event: KeyEvent): Boolean {
    when (event.keyCode) {
      KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
        val key = event.deviceId to event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN && (axis != 0f || focusPending)) blockedKeys.add(key)
        return if (event.action == KeyEvent.ACTION_UP) blockedKeys.remove(key) || axis != 0f || focusPending
        else key in blockedKeys
      }
    }
    val direction = when (event.keyCode) {
      KeyEvent.KEYCODE_BUTTON_L2 -> -1
      KeyEvent.KEYCODE_BUTTON_R2 -> 1
      else -> return false
    }
    val step = onLetter ?: return false
    val device = event.device ?: return false
    val pad = devices.getOrPut(device.id) { Device(device) }
    val trigger = if (direction < 0) pad.left else pad.right
    if (trigger.key(event.action == KeyEvent.ACTION_DOWN && !event.isCanceled) && event.repeatCount == 0) step(direction)
    return true
  }

  private fun motion(event: MotionEvent) {
    val device = event.device ?: return
    val pad = devices.getOrPut(device.id) { Device(device) }
    val stickAxis = if (horizontal) pad.horizontal else pad.vertical
    if (stickAxis != null) {
      val value = event.getAxisValue(stickAxis)
      val deadZone = maxOf(.20f, device.getMotionRange(stickAxis)?.flat ?: 0f).coerceAtMost(.95f)
      val strength = ((abs(value) - deadZone) / (1f - deadZone)).coerceIn(0f, 1f) * value.sign
      if (strength != 0f || device.id == stickDevice) {
        stickDevice = device.id
        axis = strength
      }
    }
    val step = onLetter ?: return
    if (pad.leftAxis?.let { pad.left.axis(event.getAxisValue(it)) } == true) step(-1)
    if (pad.rightAxis?.let { pad.right.axis(event.getAxisValue(it)) } == true) step(1)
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
  val move by rememberUpdatedState<(Int) -> Unit> { direction ->
    letters?.step(current(), direction)?.let { (letter, index) ->
      input.requestInputMode(InputMode.Keyboard)
      gamepad.stopStick()
      jump(index)
      gamepad.showLetter(letter)
    }
  }
  DisposableEffect(gamepad, letters) {
    val action: ((Int) -> Unit)? = if (letters == null) null else { direction -> move(direction) }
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
