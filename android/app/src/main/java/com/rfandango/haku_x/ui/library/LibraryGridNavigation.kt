package com.rfandango.haku_x.ui.library

import android.net.Uri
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
  private val visible = mutableMapOf<Uri, FocusRequester>()
  var current: Uri? = null
  var jumpTo by mutableStateOf<Int?>(null)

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

internal fun LazyGridState.isCardFullyVisible(index: Int, focusScale: Float): Boolean {
  val viewport = layoutInfo
  val item = viewport.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
  return item.isFullyVisible(viewport, focusScale)
}

private fun LazyGridItemInfo.isFullyVisible(viewport: LazyGridLayoutInfo, focusScale: Float): Boolean {
  val margin = size.height * (focusScale - 1f) / 2f
  return offset.y - margin >= viewport.viewportStartOffset && offset.y + size.height + margin <= viewport.viewportEndOffset
}

@Composable
internal fun rememberLibraryGridFocus(
  gamepad: LibraryGamepad, grid: LazyGridState, games: List<Game>, enabled: Boolean, recentOnly: Boolean,
  focusScale: Float,
): LibraryGridFocus {
  val focus = remember(grid) { LibraryGridFocus() }
  val indices = remember(games) { games.mapIndexed { index, game -> game.uri to index }.toMap() }
  val input = LocalInputModeManager.current
  val focusManager = LocalFocusManager.current
  val maxSpeed = with(LocalDensity.current) { 1800.dp.toPx() }

  LibraryLetterNavigation(gamepad, games, enabled && !recentOnly,
    current = { focus.jumpTo ?: indices[focus.current] },
    jump = {
      gamepad.focusPending = true
      focus.jumpTo = it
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

  LaunchedEffect(gamepad, grid, enabled, maxSpeed, focusScale) {
    if (!enabled) return@LaunchedEffect
    var scrolled = false
    var startColumn = 0
    snapshotFlow { gamepad.axis != 0f }.collectLatest { active ->
      if (active) {
        input.requestInputMode(InputMode.Keyboard)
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
