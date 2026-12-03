package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameSynopses
import com.rfandango.haku_x.data.LibraryPresentation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
internal fun GameBoxCarousel(
  feed: List<Game>,
  info: Map<Uri, DiscInfo>,
  icons: Map<Uri, ImageBitmap>,
  unavailable: Set<Uri>,
  presentation: LibraryPresentation,
  coverRevision: Int,
  query: String,
  recentOnly: Boolean,
  perspective: Boolean,
  launchGame: (Game) -> Unit,
  openGame: (Game, DiscInfo?) -> Unit,
  returningGame: String?,
) {
  var pageAnchor by key(query, recentOnly) { rememberSaveable { mutableIntStateOf(0) } }
  val returnIndex = feed.indexOfFirst { it.uri.toString() == returningGame }
  val returnFocus = rememberLibraryReturnFocus(returnIndex >= 0)
  LaunchedEffect(returnIndex) { if (returnIndex >= 0) pageAnchor = returnIndex }
  val page = Math.floorMod(pageAnchor, feed.size)
  val game = feed[page]
  val cache = LocalContext.current.cacheDir
  val descriptions by produceState<Map<Long, String>>(emptyMap(), cache) { value = GameSynopses.load(cache) }
  val description = info[game.uri]?.let { descriptions[it.titleId] }
  val scope = rememberCoroutineScope()
  val mirrored = !perspective && LocalLayoutDirection.current == LayoutDirection.Rtl
  val stepDirection = if (mirrored) -1 else 1
  val motion = remember { Animatable(0f) }
  var drag by remember { mutableFloatStateOf(0f) }
  var bufferBefore by remember { mutableIntStateOf(1) }
  var bufferAfter by remember { mutableIntStateOf(1) }
  var focused by remember { mutableStateOf(false) }
  fun moveBy(step: Int) {
    val actualStep = if (feed.size == 1) 0 else step
    val from = (motion.value + drag + actualStep * stepDirection).coerceIn(-18f, 18f)
    drag = 0f
    if (actualStep == 0 && from == 0f) return
    pageAnchor += actualStep
    bufferBefore = 1 + ceil(from.coerceAtLeast(0f)).toInt()
    bufferAfter = 1 + ceil((-from).coerceAtLeast(0f)).toInt()
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      motion.snapTo(from)
      motion.animateTo(0f, tween((240 + 24 * from.absoluteValue).roundToInt().coerceAtMost(400)))
      bufferBefore = 1
      bufferAfter = 1
    }
  }

  val colors = MaterialTheme.colorScheme
  val shelfBackground = if (perspective) {
    Modifier.background(Brush.verticalGradient(listOf(
      colors.surfaceContainerHigh, colors.surfaceContainerLowest, colors.surfaceContainer,
    )))
  } else Modifier
  BoxWithConstraints(Modifier.fillMaxSize().then(shelfBackground)) {
    val compact = maxHeight < 244.dp
    val headerLines = if (compact) 1 else 2
    val titleInset = if (perspective) maxWidth * .067f else 16.dp

    @Composable
    fun Arrow(step: Int) {
      val previous = step < 0
      IconButton(enabled = feed.size > 1, onClick = { moveBy(step) }) {
        Icon(
          if (previous) Icons.AutoMirrored.Filled.KeyboardArrowLeft else Icons.AutoMirrored.Filled.KeyboardArrowRight,
          stringResource(if (previous) R.string.ui_carousel_previous else R.string.ui_carousel_next),
        )
      }
    }

    Column(Modifier.fillMaxSize()) {
      Row(Modifier.fillMaxWidth().padding(start = titleInset, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          // Keep the shelf dimensions fixed when the selected game's text changes.
          Text(game.title, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            minLines = headerLines, maxLines = headerLines, overflow = TextOverflow.Ellipsis)
          Text(description.orEmpty(), minLines = headerLines, maxLines = headerLines, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
          if (compact) CarouselPosition(game.uri in unavailable, page, feed.size)
        }
        TextButton(onClick = { openGame(game, info[game.uri]) }) {
          Text(stringResource(R.string.ui_carousel_details))
        }
        if (compact) {
          Arrow(-1)
          Arrow(1)
        }
      }

      CarouselShelf(
        gameCount = feed.size,
        perspective = perspective,
        pageAnchor = pageAnchor,
        stepDirection = stepDirection,
        modifier = Modifier.weight(1f).fillMaxWidth()
          .focusRequester(returnFocus).onFocusChanged { focused = it.isFocused }
          .onPreviewKeyEvent { event ->
            when (event.key) {
              Key.DirectionLeft, Key.DirectionRight -> {
                if (event.type == KeyEventType.KeyDown) {
                  moveBy(if (event.key == Key.DirectionLeft) -stepDirection else stepDirection)
                }
                true
              }
              Key.DirectionCenter, Key.ButtonA, Key.Enter -> {
                if (event.type == KeyEventType.KeyUp) launchGame(game)
                true
              }
              Key.ButtonY, Key.Menu -> {
                if (event.type == KeyEventType.KeyUp) openGame(game, info[game.uri])
                true
              }
              else -> false
            }
          }.focusable(),
        bufferBefore = bufferBefore,
        bufferAfter = bufferAfter,
        motionOffset = { motion.value + drag },
        onDragStart = { scope.launch(start = CoroutineStart.UNDISPATCHED) { motion.stop() } },
        onDrag = { drag = it },
        onMove = { moveBy(it * stepDirection) },
      ) { depth, caseModifier ->
        val step = depth * stepDirection
        val item = feed[Math.floorMod(pageAnchor + step, feed.size)]
        CarouselCase(item, info[item.uri], icons[item.uri], presentation, coverRevision, depth == 0, focused,
          caseModifier, onClick = { if (depth == 0) launchGame(item) else moveBy(step) },
          onDetails = { openGame(item, info[item.uri]) })
      }

      if (!compact) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Arrow(-1)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
          CarouselPosition(game.uri in unavailable, page, feed.size)
        }
        Arrow(1)
      }
    }
  }
}

@Composable
private fun CarouselPosition(offline: Boolean, page: Int, total: Int) {
  if (offline) Text(stringResource(R.string.library_source_offline), textAlign = TextAlign.Center,
    style = MaterialTheme.typography.labelSmall)
  if (total > 1) Text(stringResource(R.string.ui_carousel_position, page + 1, total),
    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CarouselCase(
  game: Game, disc: DiscInfo?, icon: ImageBitmap?, presentation: LibraryPresentation, revision: Int,
  selected: Boolean, focused: Boolean, modifier: Modifier, onClick: () -> Unit, onDetails: () -> Unit,
) {
  val highlight = if (selected) Modifier.border(if (focused) 2.dp else 1.dp, MaterialTheme.colorScheme.primary,
    RoundedCornerShape(5.dp)) else Modifier
  GameCover(game, disc, icon, presentation, revision,
    modifier.then(highlight).focusProperties { canFocus = false }
      .semantics {
        contentDescription = game.title
        this.selected = selected
      }.combinedClickable(onClick = onClick, onLongClick = onDetails))
}

private data class ShelfCase(val depth: Int, val left: Dp, val width: Dp)

@Composable
private fun CarouselShelf(
  gameCount: Int, perspective: Boolean, pageAnchor: Int, stepDirection: Int,
  modifier: Modifier, bufferBefore: Int, bufferAfter: Int,
  motionOffset: () -> Float, onDragStart: () -> Unit, onDrag: (Float) -> Unit, onMove: (Int) -> Unit,
  case: @Composable (Int, Modifier) -> Unit,
) {
  val move by rememberUpdatedState(onMove)
  val startDrag by rememberUpdatedState(onDragStart)
  val drag by rememberUpdatedState(onDrag)
  BoxWithConstraints(modifier.clipToBounds()) {
    val layouts = remember(gameCount, perspective, maxWidth, maxHeight) {
      shelfLayout(gameCount, perspective, maxWidth, maxHeight)
    }
    val frontWidth = layouts.first { it.depth == 0 }.width
    val first = layouts.first().depth
    val last = layouts.last().depth
    val middle = (first + last) / 2f
    val depths = if (gameCount == 1) 0..0 else (first - bufferBefore)..(last + bufferAfter)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
      Layout(
        modifier = Modifier.fillMaxSize().pointerInput(gameCount, frontWidth) {
          if (gameCount <= 1) return@pointerInput
          val stepPixels = (.9f * frontWidth.toPx()).coerceAtLeast(1f)
          val threshold = minOf(26.dp.toPx() / stepPixels, .4f)
          var distance = 0f
          detectHorizontalDragGestures(
            onDragStart = { distance = 0f; startDrag() },
            onDragCancel = { move(0) },
            onDragEnd = {
              move(if (distance.absoluteValue < threshold) 0 else if (distance < 0f) 1 else -1)
            },
          ) { _, delta ->
            distance = (distance + delta / stepPixels).coerceIn(-1f, 1f)
            drag(distance)
          }
        },
        content = {
          for (depth in depths) {
            // Move the existing cover composition with the game as the anchor advances.
            key(pageAnchor + depth * stepDirection) {
              case(depth, Modifier.fillMaxSize())
            }
          }
        },
      ) { measurables, constraints ->
        val widthPx = frontWidth.roundToPx().coerceAtLeast(1)
        val heightPx = (frontWidth * 1.5f).roundToPx().coerceAtLeast(1)
        val placeables = measurables.map { it.measure(Constraints.fixed(widthPx, heightPx)) }
        val lefts = layouts.map { it.left.toPx() }
        val widths = layouts.map { it.width.toPx() }
        layout(constraints.maxWidth, constraints.maxHeight) {
          val shift = motionOffset()
          for ((index, placeable) in placeables.withIndex()) {
            val depth = depths.first + index + shift
            // Near a wrap point, show only the copy closest to the shelf's visible range.
            if (((depth - middle) / gameCount).roundToInt() != 0) continue
            val distanceOut = maxOf(first - depth, depth - last, 0f)
            if (distanceOut >= 1f) continue
            val position = depth.coerceIn(first.toFloat(), last.toFloat())
            val lower = floor(position).toInt() - first
            val upper = (lower + 1).coerceAtMost(lefts.lastIndex)
            val fraction = position - floor(position)
            val width = widths[lower] + (widths[upper] - widths[lower]) * fraction
            val exitStep = if (perspective && depth < 0f) widthPx.toFloat() else width * .8f
            val left = lefts[lower] + (lefts[upper] - lefts[lower]) * fraction + (depth - position) * exitStep
            val scale = width / widthPx
            val top = (constraints.maxHeight - heightPx * scale) / 2
            placeable.placeWithLayer(left.roundToInt(), top.roundToInt(), -depth.absoluteValue) {
              transformOrigin = TransformOrigin(0f, 0f)
              scaleX = scale
              scaleY = scale
              alpha = 1f - distanceOut
            }
          }
        }
      }
    }
  }
}

private fun shelfLayout(gameCount: Int, perspective: Boolean, width: Dp, height: Dp): List<ShelfCase> {
  val frontLimit = minOf((height - 8.dp).coerceAtLeast(0.dp) * (2f / 3), 280.dp)
  val capacity = if (perspective) when {
    width >= frontLimit * 7 -> 17
    width >= frontLimit * 5.6f -> 13
    else -> 11
  } else when {
    width >= 600.dp -> 11
    width >= 400.dp -> 9
    else -> 7
  }
  val visible = minOf(gameCount, capacity)
  val before = if (perspective) 0 else (visible - 1) / 2
  val after = when {
    perspective -> visible - 1
    visible == 2 -> 1
    else -> before
  }
  val inset = if (perspective) width * .067f else 0.dp
  val available = width - inset
  val scales = FloatArray(after + 1)
  val starts = FloatArray(after + 1)
  val clipLast = if (perspective) visible >= 11 else before >= 3
  val edgeFraction = if (clipLast) .90f else 1f

  fun measure(finalScale: Float): Float {
    for (depth in 0..after) {
      scales[depth] = finalScale.pow(depth.toFloat() / after.coerceAtLeast(1))
      if (depth > 0) {
        val distance = (depth - 1f) / (after - 1).coerceAtLeast(1)
        val overlap = .06f + .50f * distance.pow(1.25f)
        starts[depth] = starts[depth - 1] + scales[depth - 1] - scales[depth] * overlap
      }
    }
    val edge = starts.last() + scales.last() * edgeFraction
    return if (perspective) edge else 2 * edge - 1
  }

  val defaultScale = if (perspective) .29f else .53f
  var span = measure(defaultScale)
  if (clipLast && frontLimit > 0.dp && frontLimit * span < available) {
    var lower = defaultScale
    var upper = .85f
    repeat(12) {
      val middle = (lower + upper) / 2
      if (frontLimit * measure(middle) < available) lower = middle else upper = middle
    }
    span = measure(upper)
  }

  val frontWidth = minOf(frontLimit, available / span)
  val origin = if (perspective) inset else (width - frontWidth) / 2
  return (-before..after).map { depth ->
    val size = frontWidth * scales[depth.absoluteValue]
    val distance = frontWidth * starts[depth.absoluteValue]
    val left = if (depth < 0) origin + frontWidth - distance - size else origin + distance
    ShelfCase(depth, left, size)
  }
}
