package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.Game
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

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

internal class LibraryGridFocus {
  class RowMove(val uri: Uri, val direction: Int) {
    var activate = false
  }
  data class ColumnAnchor(val uri: Uri, val columns: Int, val column: Int)

  private val visible = mutableMapOf<Uri, FocusRequester>()
  var current by mutableStateOf<Uri?>(null)
  var lastSelected by mutableStateOf<Uri?>(null)
  val artwork = mutableStateMapOf<Uri, CoverArtwork>()
  val selection get() = rowMove?.uri ?: current
  var jumpTo by mutableStateOf<Int?>(null)
  var rowMove by mutableStateOf<RowMove?>(null)
  var columnAnchor: ColumnAnchor? = null

  @Composable
  fun register(uri: Uri, requester: FocusRequester) {
    DisposableEffect(uri, requester) {
      visible[uri] = requester
      onDispose {
        if (visible[uri] === requester) {
          visible.remove(uri)
          if (current == uri) current = null
        }
      }
    }
  }

  suspend fun focus(uri: Uri): Boolean {
    withFrameNanos { }
    return visible[uri]?.requestFocus() == true
  }
}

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
  focusScale: Float, alphabet: List<Game>, launchGame: (Game) -> Unit,
): LibraryGridFocus {
  val launch by rememberUpdatedState(launchGame)
  val focus = remember(grid) { LibraryGridFocus() }
  val indices = remember(games) { games.mapIndexed { index, game -> game.uri to index }.toMap() }
  val input = LocalInputModeManager.current
  val focusManager = LocalFocusManager.current
  val maxSpeed = with(LocalDensity.current) { 1800.dp.toPx() }

  val moveRow by rememberUpdatedState<(Int) -> Boolean> move@ { direction ->
    if (gamepad.axis != 0f || focus.jumpTo != null) return@move true
    val from = focus.rowMove?.uri ?: focus.current ?: return@move false
    val index = indices[from] ?: return@move false
    val columns = grid.layoutInfo.maxSpan
    if (columns <= 0) return@move false
    val column = focus.columnAnchor?.takeIf { it.uri == from && it.columns == columns }?.column ?: index % columns
    val target = adjacentLibraryRow(index, games.size, columns, column, direction)
      ?: return@move (direction > 0 || focus.rowMove != null)
    val uri = games[target].uri
    focus.columnAnchor = LibraryGridFocus.ColumnAnchor(uri, columns, column)
    focus.rowMove = LibraryGridFocus.RowMove(uri, direction)
    gamepad.focusPending = true
    true
  }
  DisposableEffect(gamepad, enabled, games) {
    val action: ((Int) -> Boolean)? = if (enabled) { direction -> moveRow(direction) } else null
    gamepad.onVerticalMove = action
    val confirm: (() -> (() -> Unit)?)? = if (enabled) {
      {
        focus.rowMove?.let { move ->
          val confirmMove: () -> Unit = {
            if (focus.rowMove === move) move.activate = true
            else if (focus.rowMove == null && focus.current == move.uri) {
              games.firstOrNull { it.uri == move.uri }?.let(launch)
            }
          }
          confirmMove
        }
      }
    } else null
    gamepad.confirmMoving = confirm
    onDispose {
      if (gamepad.onVerticalMove === action) gamepad.onVerticalMove = null
      if (gamepad.confirmMoving === confirm) gamepad.confirmMoving = null
    }
  }

  val rowMove = focus.rowMove
  LaunchedEffect(enabled, rowMove, indices) {
    if (!enabled) {
      focus.rowMove = null
      focus.columnAnchor = null
      return@LaunchedEffect
    }
    if (rowMove == null) return@LaunchedEffect
    try {
      val index = indices[rowMove.uri] ?: return@LaunchedEffect
      val viewport = grid.layoutInfo
      val first = viewport.visibleItemsInfo.firstOrNull()
      if (first != null && viewport.maxSpan > 0) {
        val delta = index / viewport.maxSpan - first.index / viewport.maxSpan
        val top = first.offset.y + delta * (first.size.height + viewport.mainAxisItemSpacing)
        val distance = libraryRowDistance(top, first.size.height, viewport.viewportEndOffset, viewport.afterContentPadding)
        if (distance != 0f) grid.animateScrollBy(distance, tween(150, easing = FastOutSlowInEasing))
      } else if (viewport.visibleItemsInfo.none { it.key == rowMove.uri.toString() }) {
        val height = viewport.visibleItemsInfo.firstOrNull { it.key == focus.current?.toString() }?.size?.height
          ?: viewport.visibleItemsInfo.firstOrNull()?.size?.height ?: 0
        val margin = (height * (focusScale - 1f) / 2f).roundToInt()
        val offset = if (rowMove.direction > 0) height + margin - viewport.viewportEndOffset
          else -viewport.viewportStartOffset - margin
        grid.animateScrollToItem(index, offset)
      }
      if (!focus.focus(rowMove.uri)) focusManager.clearFocus(force = true)
      else if (rowMove.activate && focus.rowMove === rowMove) launch(games[index])
    } finally {
      if (focus.rowMove === rowMove) {
        focus.rowMove = null
        if (focus.jumpTo == null && gamepad.axis == 0f) gamepad.focusPending = false
      }
    }
  }

  val letterIndices = remember(alphabet, indices) {
    if (games === alphabet) indices else alphabet.mapIndexed { i, game -> game.uri to i }.toMap()
  }
  LibraryLetterNavigation(gamepad, alphabet, enabled && !recentOnly,
    current = { letterIndices[focus.jumpTo?.let { games.getOrNull(it)?.uri } ?: focus.selection] },
    jump = {
      focus.rowMove = null
      focus.columnAnchor = null
      gamepad.focusPending = true
      focus.jumpTo = indices.getValue(alphabet[it].uri)
    })

  val target = focus.jumpTo
  LaunchedEffect(enabled, target, games) {
    if (!enabled) {
      focus.jumpTo = null
      return@LaunchedEffect
    }
    if (target != null) {
      try {
        games.getOrNull(target)?.let { game ->
          grid.scrollToItem(target)
          if (!focus.focus(game.uri)) focusManager.clearFocus(force = true)
        }
      } finally {
        if (focus.jumpTo == target) {
          focus.jumpTo = null
          gamepad.focusPending = false
        }
      }
    }
  }

  LaunchedEffect(gamepad, grid, enabled, maxSpeed, focusScale, focus) {
    if (!enabled) return@LaunchedEffect
    var scrolled = false
    var startColumn = 0
    snapshotFlow { gamepad.axis != 0f }.collectLatest { active ->
      if (active) {
        input.requestInputMode(InputMode.Keyboard)
        focus.rowMove = null
        focus.columnAnchor = null
        gamepad.focusPending = true
        scrolled = true
        val focusedKey = focus.current?.toString()
        startColumn = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == focusedKey }?.column ?: 0
        coroutineScope {
          // A touch scroll can preempt this mutation without dropping the stick listener.
          launch {
            grid.scroll(MutatePriority.UserInput) {
              var previous = withFrameNanos { it }
              while (gamepad.axis != 0f) {
                val now = withFrameNanos { it }
                val seconds = ((now - previous) / 1_000_000_000f).coerceIn(0f, .05f)
                previous = now
                val strength = gamepad.axis
                scrollBy(maxSpeed * strength * abs(strength) * seconds)
              }
            }
          }
        }
      } else if (scrolled) {
        scrolled = false
        try {
          if (focus.jumpTo == null) {
            val layout = grid.layoutInfo
            val visible = layout.visibleItemsInfo
            val focusedKey = focus.current?.toString()
            val current = visible.firstOrNull { it.key == focusedKey }
            if (current?.isFullyVisible(layout, focusScale) != true) {
              val middle = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
              val nearest = visible.minWithOrNull(compareBy(
                { !it.isFullyVisible(layout, focusScale) },
                { abs(it.column - startColumn) },
                { abs(it.offset.y + it.size.height / 2f - middle) },
              ))
              val uri = (nearest?.key as? String)?.let(Uri::parse)
              if (uri?.let { focus.focus(it) } != true) {
                focusManager.clearFocus(force = true)
              }
            }
          }
        } finally {
          if (focus.jumpTo == null) gamepad.focusPending = false
        }
      }
    }
  }
  return focus
}
