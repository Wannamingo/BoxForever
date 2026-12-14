package com.rfandango.haku_x.ui.library

import android.net.Uri
import android.util.Log
import com.rfandango.haku_x.BuildConfig
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.Game
import kotlin.math.abs
import com.rfandango.haku_x.data.LibraryPosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalFoundationApi::class)
internal class LibraryCardBringIntoView(private val focusScale: Float) : BringIntoViewSpec {
  override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
    val margin = size * (focusScale - 1f) / 2f
    val leading = offset - margin
    val trailing = offset + size + margin - containerSize
    if (leading >= 0f && trailing <= 0f || leading <= 0f && trailing >= 0f) return 0f
    return if (abs(leading) <= abs(trailing)) leading else trailing
  }
}

internal inline fun gridTrace(line: () -> String) {
  if (BuildConfig.DEBUG && Log.isLoggable("LibraryGrid", Log.DEBUG)) Log.d("LibraryGrid", line())
}

internal enum class GridOwner { STEP, STICK, NEUTRAL, LETTER, REFLOW, RETURN, REVEAL }

internal class GridOperation(
  val id: Long, val owner: GridOwner, val uri: Uri?, val position: LibraryPosition? = null,
  val keyboard: Boolean = true,
) {
  var job: Job? = null
  var action: (() -> Unit)? = null
}

internal class LibraryGridFocus {
  private val epoch = GridEpoch()
  private val registered = mutableStateMapOf<Uri, FocusRequester>()
  var current by mutableStateOf<Uri?>(null)
    private set
  var lastSelected by mutableStateOf<Uri?>(null)
  val artwork = mutableStateMapOf<Uri, CoverArtwork>()
  var pending by mutableStateOf<GridOperation?>(null)
    private set
  var layoutVersion by mutableIntStateOf(0)
  var preferred: Int? = null
  var pressed by mutableStateOf<Uri?>(null)
    private set
  var interacted = false
  val selection get() = pending?.uri ?: current
  val jumping get() = pending?.owner == GridOwner.LETTER

  fun cancel() {
    val old = pending
    epoch.advance()
    pending = null
    preferred = null
    pressed = null
    old?.job?.cancel()
  }

  fun start(owner: GridOwner, uri: Uri?, column: Int? = null, position: LibraryPosition? = null,
            keyboard: Boolean = true) {
    cancel()
    preferred = column
    pending = GridOperation(epoch.value, owner, uri, position, keyboard)
    gridTrace { "ctx=$layoutVersion op=${epoch.value} owner=$owner target=${uri?.hashCode()} " +
      "actual=${current?.hashCode()} col=$column" }
  }

  fun owns(op: GridOperation) = pending === op && epoch.owns(op.id)

  fun finish(op: GridOperation, success: Boolean) {
    if (!owns(op)) return
    pending = null
    if (!success) {
      // Only a subsequent fresh press on a confirmed card may activate anything.
      epoch.advance()
      pressed = null
      preferred = null
      current?.let { lastSelected = it }
      return
    }
    lastSelected = op.uri
    op.action?.invoke()
  }

  fun bind(details: Boolean, run: (Uri, Boolean) -> Unit): ((Boolean) -> Unit)? {
    val uri = selection ?: return null
    val token = epoch.value
    if (!details) pressed = uri
    return release@ { held ->
      if (!epoch.owns(token) || selection != uri) return@release
      pressed = null
      val commit = {
        if (epoch.owns(token) && current == uri) {
          epoch.advance()
          gridTrace { "activate=${uri.hashCode()} generation=$token details=${details || held}" }
          run(uri, details || held)
        }
      }
      val op = pending
      if (op == null) commit() else if (op.keyboard) op.action = commit
    }
  }

  @Composable
  fun register(uri: Uri, requester: FocusRequester) {
    DisposableEffect(uri, requester) {
      registered[uri] = requester
      onDispose {
        if (registered[uri] === requester) {
          registered.remove(uri)
          if (current == uri) current = null
        }
      }
    }
  }

  fun changed(uri: Uri, focused: Boolean) {
    if (!focused) {
      if (current == uri) {
        current = null
        if (pending == null) cancel()
      }
      return
    }
    current = uri
    gridTrace { "actual=${uri.hashCode()} logical=${selection?.hashCode()} op=${pending?.id}" }
    if (pending == null && lastSelected != uri) {
      cancel()
      lastSelected = uri
    }
  }

  suspend fun request(op: GridOperation, grid: LazyGridState, index: Int, scale: Float): Boolean {
    val uri = op.uri ?: return false
    return withTimeoutOrNull(550L) {
      while (owns(op)) {
        withFrameNanos { }
        if (!owns(op)) return@withTimeoutOrNull false
        val requester = registered[uri] ?: continue
        if (!grid.ready(index, uri, scale)) continue
        val accepted = requester.requestFocus()
        gridTrace { "request op=${op.id} registered=true accepted=$accepted actual=${current?.hashCode()}" }
        if (!owns(op)) return@withTimeoutOrNull false
        if (accepted) {
          snapshotFlow { current == uri && registered[uri] === requester && grid.ready(index, uri, scale) }
            .first { it }
          return@withTimeoutOrNull owns(op)
        }
      }
      false
    } == true
  }
}

private fun LazyGridState.ready(index: Int, uri: Uri, scale: Float): Boolean {
  val layout = layoutInfo
  val item = layout.visibleItemsInfo.firstOrNull { it.index == index && it.key == uri.toString() } ?: return false
  val visible = layout.viewportEndOffset - layout.viewportStartOffset
  return item.isFullyVisible(layout, scale) ||
    (item.size.height * scale > visible && item.offset.y < layout.viewportEndOffset &&
      item.offset.y + item.size.height > layout.viewportStartOffset)
}

internal fun <T> restoreCandidate(
  items: List<T>, old: T?, column: Int, center: Float,
  fullyVisible: (T) -> Boolean, itemColumn: (T) -> Int, itemCenter: (T) -> Float, index: (T) -> Int,
): T? = old?.takeIf(fullyVisible) ?: items.minWithOrNull(compareBy(
  { !fullyVisible(it) }, { abs(itemColumn(it) - column) }, { abs(itemCenter(it) - center) }, index,
))

internal fun adjacentLibraryRow(index: Int, count: Int, columns: Int, column: Int, direction: Int): Int? {
  if (columns <= 0 || index !in 0 until count) return null
  val start = (index / columns + direction) * columns
  if (start !in 0 until count) return null
  return (start + column).coerceAtMost(count - 1)
}

internal fun LazyGridState.isCardFullyVisible(index: Int, focusScale: Float): Boolean {
  val viewport = layoutInfo
  val item = viewport.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
  return item.isFullyVisible(viewport, focusScale)
}

private fun LazyGridItemInfo.isFullyVisible(viewport: LazyGridLayoutInfo, focusScale: Float): Boolean {
  val margin = size.height * (focusScale - 1f) / 2f
  return offset.y - margin >= viewport.viewportStartOffset && offset.y + size.height + margin <= viewport.viewportEndOffset
}

/** Distances use lazy grid coordinates, in which the first row starts at zero inside the padding. */
internal fun libraryRowDistance(top: Int, height: Int, bottom: Int, padding: Int): Float {
  val lastTop = (bottom - padding - height).coerceAtLeast(0)
  return (top - top.coerceIn(0, lastTop)).toFloat()
}

@Composable
internal fun rememberLibraryGridFocus(
  gamepad: LibraryGamepad, grid: LazyGridState, games: List<Game>, enabled: Boolean, recentOnly: Boolean,
  focusScale: Float, alphabet: List<Game>, layout: Any, query: String,
  returningGame: String?, position: LibraryPosition?, restoreReady: Boolean, onRestored: () -> Unit,
  toToolbar: () -> Unit, activate: (Game, Boolean) -> Unit,
): LibraryGridFocus {
  val focus = remember(grid) { LibraryGridFocus() }
  val indices = remember(games) { games.mapIndexed { index, game -> game.uri to index }.toMap() }
  val order = remember(indices) { indices.keys.toList() }
  val latest by rememberUpdatedState(games)
  val action by rememberUpdatedState(activate)
  val restored by rememberUpdatedState(onRestored)
  val input = LocalInputModeManager.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val maxSpeed = with(LocalDensity.current) { 1800.dp.toPx() }

  fun interact() {
    focus.interacted = true
    if (returningGame != null) restored()
  }

  fun move(step: GridStep): Boolean {
    if (gamepad.toolbarFocused) return false
    if (gamepad.axis != 0f) return true
    val from = focus.selection ?: return false
    val index = indices[from] ?: return false
    val columns = grid.layoutInfo.maxSpan
    if (columns <= 0) return false
    val target = gridDestination(index, games.size, columns, focus.preferred, step, rtl)
    if (target == null) {
      if (step != GridStep.UP) return true
      if (focus.pending == null) return false // normal Compose traversal to toolbar
      interact()
      focus.cancel()
      toToolbar()
      return true
    }
    interact()
    gamepad.cancelLetterRepeat()
    input.requestInputMode(InputMode.Keyboard)
    focus.start(GridOwner.STEP, games[target.index].uri, target.column)
    return true
  }

  fun stick(active: Boolean) {
    val view = grid.layoutInfo
    if (active) {
      input.requestInputMode(InputMode.Keyboard)
      interact()
      val from = focus.selection
      val col = focus.preferred ?: indices[from]?.rem(view.maxSpan.coerceAtLeast(1)) ?: 0
      focus.start(GridOwner.STICK, from, col)
    } else {
      val old = focus.pending?.takeIf { it.owner == GridOwner.STICK } ?: return
      // Neutral is handled synchronously, before the next KeyEvent can overtake it.
      val visible = view.visibleItemsInfo.filter { games.getOrNull(it.index)?.uri?.toString() == it.key }
      val nearest = restoreCandidate(visible, visible.find { it.key == old.uri?.toString() }, focus.preferred ?: 0,
        (view.viewportStartOffset + view.viewportEndOffset) / 2f, { it.isFullyVisible(view, focusScale) },
        { it.column }, { it.offset.y + it.size.height / 2f }, { it.index })
      if (nearest == null) focus.cancel()
      else focus.start(GridOwner.NEUTRAL, games[nearest.index].uri, focus.preferred)
    }
  }

  val handlers by rememberUpdatedState(LibraryGamepad.GridInput(
    move = ::move, stick = ::stick, cancel = focus::cancel,
    owns = { !gamepad.toolbarFocused && (focus.selection != null || focus.pending != null) },
    bind = { details ->
      interact()
      focus.bind(details) { uri, open -> latest.firstOrNull { it.uri == uri }?.let { action(it, open) } }
    },
  ))
  DisposableEffect(gamepad, enabled, focus) {
    val owner = if (!enabled) null else LibraryGamepad.GridInput(
      { handlers.move(it) }, { handlers.bind(it) }, { handlers.stick(it) },
      { handlers.cancel() }, { handlers.owns() },
    )
    gamepad.grid = owner
    onDispose {
      if (gamepad.grid === owner) gamepad.grid = null
      focus.cancel()
    }
  }

  // Capture the active identity before LazyGrid disposes old cells during a reflow.
  val selected = focus.selection
  var previous by remember { mutableStateOf<List<Uri>?>(null) }
  DisposableEffect(layout, order, query, rtl) {
    val before = previous
    previous = order
    focus.layoutVersion++
    if (before != null) {
      gamepad.cancelGrid()
      if (selected != null && enabled && !gamepad.toolbarFocused && input.inputMode == InputMode.Keyboard) {
        val fallback = before.indexOf(selected).coerceIn(0, games.lastIndex)
        val uri = selected.takeIf(indices::containsKey) ?: games[fallback].uri
        focus.start(GridOwner.REFLOW, uri)
      }
    }
    onDispose { }
  }

  DisposableEffect(enabled, restoreReady, returningGame, order, layout) {
    if (enabled && restoreReady && returningGame != null) {
      val uri = games.firstOrNull { it.uri.toString() == returningGame }?.uri
      if (uri == null || focus.interacted || gamepad.toolbarFocused) restored()
      else {
        if (position?.keyboard == true && gamepad.connected) input.requestInputMode(InputMode.Keyboard)
        focus.start(GridOwner.RETURN, uri, position = position,
          keyboard = input.inputMode == InputMode.Keyboard && position?.keyboard != false)
      }
    }
    onDispose { }
  }

  val letterIndices = remember(alphabet) { alphabet.mapIndexed { i, game -> game.uri to i }.toMap() }
  LibraryLetterNavigation(gamepad, alphabet, enabled && !recentOnly,
    current = { letterIndices[focus.selection] },
    jump = {
      interact()
      focus.start(GridOwner.LETTER, alphabet[it].uri)
    })

  val op = focus.pending
  LaunchedEffect(op) {
    if (op == null || !focus.owns(op)) return@LaunchedEffect
    op.job = coroutineContext[Job]
    var success = false
    try {
      if (op.owner == GridOwner.STICK) {
        grid.scroll(MutatePriority.UserInput) {
          var previousTime = withFrameNanos { it }
          while (focus.owns(op) && gamepad.axis != 0f) {
            val now = withFrameNanos { it }
            if (!focus.owns(op)) break
            val seconds = ((now - previousTime) / 1_000_000_000f).coerceIn(0f, .05f)
            previousTime = now
            val strength = gamepad.axis
            scrollBy(maxSpeed * strength * abs(strength) * seconds)
          }
        }
        return@LaunchedEffect
      }
      val uri = op.uri ?: return@LaunchedEffect
      val index = indices[uri] ?: return@LaunchedEffect
      if (op.owner == GridOwner.REFLOW || op.owner == GridOwner.RETURN) {
        withFrameNanos { }
        if (!focus.owns(op)) return@LaunchedEffect
        op.position?.let { saved ->
          val anchor = games.indexOfFirst { it.uri.toString() == saved.anchor }
          if (anchor >= 0) grid.scrollToItem(anchor, saved.offset)
        }
        if (!focus.owns(op)) return@LaunchedEffect
      }
      val view = grid.layoutInfo
      val first = view.visibleItemsInfo.firstOrNull()
      if (op.owner == GridOwner.LETTER) grid.scrollToItem(index)
      else if (!grid.ready(index, uri, focusScale)) {
        if ((op.owner == GridOwner.STEP || op.owner == GridOwner.REVEAL || op.owner == GridOwner.NEUTRAL) &&
          first != null && view.maxSpan > 0) {
          val delta = index / view.maxSpan - first.index / view.maxSpan
          val top = first.offset.y + delta * (first.size.height + view.mainAxisItemSpacing)
          val distance = libraryRowDistance(top, first.size.height, view.viewportEndOffset, view.afterContentPadding)
          if (distance != 0f) grid.animateScrollBy(distance, tween(150, easing = FastOutSlowInEasing))
        } else grid.scrollToItem(index)
      }
      if (!focus.owns(op)) return@LaunchedEffect
      gridTrace { "op=${op.id} first=${grid.firstVisibleItemIndex} offset=${grid.firstVisibleItemScrollOffset} " +
        "visible=${grid.layoutInfo.visibleItemsInfo.map { it.index }}" }
      success = if (op.keyboard) focus.request(op, grid, index, focusScale) else grid.ready(index, uri, focusScale)
      if (focus.owns(op) && success && op.owner == GridOwner.RETURN) restored()
    } finally {
      focus.finish(op, success)
    }
  }
  return focus
}
