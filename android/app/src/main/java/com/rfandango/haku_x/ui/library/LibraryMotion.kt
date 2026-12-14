package com.rfandango.haku_x.ui.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.Game
import kotlin.math.abs

/** One moving outline. Read the actual scroll offset at draw time so it follows touch and stick too. */
@Composable
internal fun Modifier.libraryOutline(
  grid: LazyGridState, focus: LibraryGridFocus, games: List<Game>, scale: Float, maxWidth: Dp,
  color: Color, showcase: Boolean, listFill: Color? = null,
): Modifier {
  val uri = focus.selection ?: return this
  val index = remember(games, uri) { games.indexOfFirst { it.uri == uri } }
  if (index < 0) return this
  val columns by remember(grid) { derivedStateOf { grid.layoutInfo.maxSpan.coerceAtLeast(1) } }
  val row = index / columns
  val col = index % columns
  return key(columns, focus.layoutVersion) {
    val previous = remember(columns) { intArrayOf(row, col) }
    val nearby = abs(previous[0] - row) <= 1 && abs(previous[1] - col) <= 1
    SideEffect { previous[0] = row; previous[1] = col }
    val x by animateFloatAsState(col.toFloat(), if (nearby && listFill == null) tween(112) else snap(), label = "Focus column")
    val slide = nearby && (listFill == null || previous[1] == col)
    val y by animateFloatAsState(row.toFloat(),
      if (slide) tween(if (listFill == null) 150 else 90, easing = FastOutSlowInEasing) else snap(), label = "Focus row")
    drawWithContent {
      if (listFill == null) drawContent()
      val view = grid.layoutInfo
      val first = view.visibleItemsInfo.firstOrNull()
      if (first == null || columns != view.maxSpan || focus.jumping ||
        games.getOrNull(first.index)?.uri?.toString() != first.key) {
        if (listFill != null) drawContent()
        return@drawWithContent
      }
      val rowHeight = first.size.height
      val pitch = rowHeight + view.mainAxisItemSpacing
      val cy = first.offset.y - view.viewportStartOffset + (y - first.index / columns) * pitch + rowHeight / 2f
      val horizontal = (size.width - 32.dp.toPx() + 8.dp.toPx()) / columns
      val fromStart = 12.dp.toPx() + (x + .5f) * horizontal
      val cx = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) fromStart else size.width - fromStart
      if (listFill != null) {
        val left = cx - first.size.width / 2f
        val bounds = Offset(left, cy - rowHeight / 2f)
        val extent = Size(first.size.width.toFloat(), rowHeight.toFloat())
        val radius = CornerRadius(7.dp.toPx())
        clipRect {
          drawRoundRect(listFill, bounds, extent, radius)
          drawRoundRect(color, bounds, extent, radius, style = Stroke(1.5.dp.toPx()))
          drawRoundRect(color, Offset(left + 4.dp.toPx(), cy - rowHeight * .24f),
            Size(2.5.dp.toPx(), rowHeight * .48f), CornerRadius(2.dp.toPx()))
        }
        gridTrace { "list=$bounds/$extent viewport=$size" }
        drawContent()
        return@drawWithContent
      }
      val art = focus.artwork[uri]?.bitmap
      val aspect = if (art != null) art.width.toFloat() / art.height else 2f / 3f
      val w = minOf(first.size.width.toFloat(), maxWidth.toPx(), rowHeight * aspect) * scale
      val h = w / aspect
      val stroke = if (showcase) 2.dp.toPx() else 2.3.dp.toPx()
      val bounds = Offset(cx - w / 2 - stroke / 2, cy - h / 2 - stroke / 2)
      clipRect {
        drawRoundRect(color, bounds, Size(w + stroke, h + stroke), CornerRadius(4.dp.toPx()), style = Stroke(stroke))
      }
      gridTrace { "cover=$bounds/${w}x$h viewport=$size" }
    }
  }
}

@Composable
internal fun LibraryShowcase(
  game: Game, art: CoverArtwork?, icon: ImageBitmap?, offline: Boolean, open: () -> Unit,
  grid: @Composable () -> Unit,
) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val wide = maxWidth >= maxHeight && maxWidth >= 360.dp
    val short = maxHeight < 250.dp * scale
    val previewShare = if (maxWidth < 480.dp * scale) .38f else .33f
    @Composable
    fun Preview(modifier: Modifier) {
      // The preview uses the same decoded image as the selected cell. It must not steal D-pad focus.
      Box(modifier.focusProperties { canFocus = false }.clickable(onClick = open).padding(10.dp)) {
        Crossfade(game.uri, Modifier.fillMaxSize(), tween(130), label = "Showcase artwork") { uri ->
          val current = uri == game.uri
          val title = remember(uri) { game.title }
          val previous = remember(uri) { mutableStateOf(art) }
          val previousIcon = remember(uri) { mutableStateOf(icon) }
          if (current) SideEffect { previous.value = art; previousIcon.value = icon }
          @Composable
          fun Cover(modifier: Modifier) {
            GameCover(if (current) icon else previousIcon.value, if (current) art else previous.value,
              modifier, uri.takeIf { current }, title, preview = true)
          }
          @Composable
          fun Caption() {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = if (short) 1 else 2,
              overflow = TextOverflow.Ellipsis)
            if (offline) OfflineGameLabel()
            else if (!short) Text(stringResource(R.string.ui_library_play), color = MaterialTheme.colorScheme.primary,
              style = MaterialTheme.typography.labelLarge)
          }
          if (wide) Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Cover(Modifier.weight(1f).fillMaxWidth())
            Caption()
          } else Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Cover(Modifier.fillMaxHeight().aspectRatio(2f / 3f))
            Column(Modifier.weight(1f)) { Caption() }
          }
        }
      }
    }
    if (wide) Row(Modifier.fillMaxSize()) {
      Preview(Modifier.fillMaxWidth(previewShare).fillMaxHeight())
      Box(Modifier.weight(1f)) { grid() }
    } else Column(Modifier.fillMaxSize()) {
      Preview(Modifier.fillMaxWidth().fillMaxHeight(.29f))
      Box(Modifier.weight(1f)) { grid() }
    }
  }
}
