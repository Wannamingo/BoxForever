package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.rfandango.haku_x.ui.theme.appInDarkTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryPresentation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private const val REPEAT_MS = 110
private const val HOLD_MS = 350L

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
  coverSize: Int,
  haptics: Boolean,
  gamepad: LibraryGamepad,
  navigationEnabled: Boolean,
  highlightFocus: Boolean,
) {
  val returnIndex = remember(feed, returningGame) { feed.indexOfFirst { it.uri.toString() == returningGame } }
  // Page numbers describe the current order only. A scan can reorder a feed without changing its size.
  val order = remember(feed) { feed.map { it.uri.toString() } }
  var selectedUri by key(query, recentOnly) { rememberSaveable { mutableStateOf(returningGame) } }
  var pageAnchor by remember(query, recentOnly, order) {
    mutableIntStateOf(order.indexOf(selectedUri).coerceAtLeast(0))
  }
  val returnFocus = rememberLibraryReturnFocus(returnIndex >= 0)
  var restored by remember(returningGame) { mutableStateOf(false) }
  LaunchedEffect(returnIndex) {
    if (!restored && returnIndex >= 0) {
      pageAnchor = returnIndex
      restored = true
    }
  }
  val page = Math.floorMod(pageAnchor, feed.size)
  val game = feed[page]
  SideEffect { selectedUri = game.uri.toString() }
  val scope = rememberCoroutineScope()
  val mirrored = !perspective && LocalLayoutDirection.current == LayoutDirection.Rtl
  val stepDirection = if (mirrored) -1 else 1
  val motion = remember(query, recentOnly, order) { Animatable(0f) }
  var drag by remember(motion) { mutableFloatStateOf(0f) }
  var bufferBefore by remember(motion) { mutableIntStateOf(1) }
  var bufferAfter by remember(motion) { mutableIntStateOf(1) }
  var focused by remember { mutableStateOf(false) }
  var heldKey by remember { mutableStateOf<Key?>(null) }
  var repeatJob by remember { mutableStateOf<Job?>(null) }
  var repeating by remember { mutableStateOf(false) }
  val fast by animateFloatAsState(if (repeating || gamepad.axis.absoluteValue > .65f) 1f else 0f,
    tween(135), label = "Carousel tilt")
  fun release() {
    repeatJob?.cancel()
    repeatJob = null
    heldKey = null
    repeating = false
  }
  DisposableEffect(navigationEnabled, focused, motion, stepDirection) {
    onDispose { release() }
  }
  fun moveBy(step: Int, fastStep: Boolean = false, jump: Boolean = false) {
    val actualStep = if (feed.size == 1) 0 else step
    // Keep the current fractional position on reversals. Large letter jumps must not
    // compose intervening titles or let a long queue continue after key-up.
    val from = if (jump) 0f else (motion.value + drag + actualStep * stepDirection).coerceIn(-3f, 3f)
    drag = 0f
    if (actualStep == 0 && from == 0f) return
    pageAnchor += actualStep
    selectedUri = order[Math.floorMod(pageAnchor, order.size)]
    bufferBefore = 1 + ceil(from.coerceAtLeast(0f)).toInt()
    bufferAfter = 1 + ceil((-from).coerceAtLeast(0f)).toInt()
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      motion.snapTo(from)
      if (!jump) motion.animateTo(0f, tween(carouselDuration(perspective, fastStep),
        easing = if (fastStep) LinearEasing else FastOutSlowInEasing))
      bufferBefore = 1
      bufferAfter = 1
    }
  }
  fun press(key: Key) {
    if (heldKey == key || feed.size == 1) return
    release()
    val step = if (key == Key.DirectionLeft) -stepDirection else stepDirection
    heldKey = key
    moveBy(step)
    repeatJob = scope.launch {
      delay(HOLD_MS)
      repeating = true
      while (heldKey == key && focused && gamepad.connected && gamepad.enabled) {
        moveBy(step, fastStep = true)
        delay(REPEAT_MS.toLong())
      }
    }
  }
  LaunchedEffect(gamepad.connected) { if (!gamepad.connected) release() }
  LibraryLetterNavigation(gamepad, feed, navigationEnabled && !recentOnly,
      current = { Math.floorMod(pageAnchor, feed.size) }) { target ->
    release()
    returnFocus.requestFocus()
    val delta = target - Math.floorMod(pageAnchor, feed.size)
    moveBy(delta, jump = delta.absoluteValue > 1)
  }
  LibraryStickSteps(gamepad, navigationEnabled && feed.size > 1) { direction ->
    release()
    returnFocus.requestFocus()
    moveBy(direction * stepDirection, fastStep = gamepad.axis.absoluteValue > .65f)
  }

  val colors = MaterialTheme.colorScheme
  val dark = appInDarkTheme()
  val accent = if (perspective) {
    if (dark) Color(0xFF78DFFD) else Color(0xFF006681)
  } else colors.primary
  val backdrop = if (dark && perspective && colors.surface != Color.Black) Color(0xFF0A121B) else colors.surface
  val launching = LocalLibraryLaunchTransition.current?.active != null
  BoxWithConstraints(Modifier.fillMaxSize().background(backdrop)) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val hints = maxHeight >= 330.dp * scale && maxWidth >= 520.dp * scale && gamepad.connected
    Column(Modifier.fillMaxSize()) {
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

      CarouselShelf(
        gameCount = feed.size,
        perspective = perspective,
        coverSize = coverSize,
        pageAnchor = pageAnchor,
        stepDirection = stepDirection,
        modifier = Modifier.weight(1f).fillMaxWidth()
          .focusRequester(returnFocus).onFocusChanged { focused = it.isFocused }
          .onPreviewKeyEvent { event ->
            when (event.key) {
              Key.DirectionLeft, Key.DirectionRight -> {
                if (event.type == KeyEventType.KeyUp || event.nativeKeyEvent.isCanceled) {
                  if (heldKey == event.key) release()
                } else if (navigationEnabled && event.type == KeyEventType.KeyDown &&
                  event.nativeKeyEvent.repeatCount == 0) press(event.key)
                true
              }
              Key.DirectionCenter, Key.ButtonA, Key.Enter -> {
                if (navigationEnabled && event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                  release()
                  launchGame(feed[Math.floorMod(pageAnchor, feed.size)])
                }
                true
              }
              Key.ButtonY, Key.Menu -> {
                if (navigationEnabled && event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
                  release()
                  val target = feed[Math.floorMod(pageAnchor, feed.size)]
                  openGame(target, info[target.uri])
                }
                true
              }
              else -> false
            }
          }.focusable(),
        bufferBefore = bufferBefore,
        bufferAfter = bufferAfter,
        accent = accent, speed = { fast },
        motionOffset = { motion.value + drag },
        onDragStart = { release(); scope.launch(start = CoroutineStart.UNDISPATCHED) { motion.stop() } },
        onDrag = { drag = it },
        onMove = { moveBy(it * stepDirection) },
      ) { depth, caseModifier ->
        val step = depth * stepDirection
        val item = feed[Math.floorMod(pageAnchor + step, feed.size)]
        CarouselCase(item, info[item.uri], icons[item.uri], presentation, coverRevision, depth == 0, focused,
          perspective, accent, launching, { (depth + motion.value + drag).absoluteValue },
          caseModifier, onClick = { if (depth == 0) launchGame(item) else moveBy(step) },
          onDetails = { openGame(item, info[item.uri]) }, haptics = haptics, highlightFocus = highlightFocus)
      }

      BoxWithConstraints(Modifier.fillMaxWidth()) {
        val roomy = maxWidth >= 600.dp * scale
        val showPosition = maxWidth >= 366.dp * scale
        val captionHeight = if (game.uri in unavailable) maxOf(52.dp, 44.dp * scale) else maxOf(48.dp, 26.dp * scale)
        Row(Modifier.fillMaxWidth().height(captionHeight).padding(horizontal = if (showPosition) 10.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text(game.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurface,
              style = if (roomy) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
            if (game.uri in unavailable) OfflineGameLabel()
          }
          Arrow(-1)
          if (roomy && feed.size > 1) {
            val count = minOf(feed.size, 16)
            Canvas(Modifier.widthIn(max = 168.dp).width((count * 10).dp).height(18.dp)) {
              val pitch = size.width / count
              val point = if (feed.size <= count) page else (page * (count - 1f) / (feed.size - 1)).roundToInt()
              repeat(count) { i ->
                drawCircle(if (i == point) accent else colors.onSurfaceVariant.copy(alpha = .46f),
                  (if (i == point) 3.5.dp else 1.8.dp).toPx(), Offset((i + .5f) * pitch, center.y))
              }
            }
          }
          Arrow(1)
          if (showPosition && feed.size > 1) Text(stringResource(R.string.ui_carousel_position, page + 1, feed.size),
            maxLines = 1, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
          if (!hints) TextButton(onClick = { openGame(game, info[game.uri]) },
            modifier = if (roomy) Modifier.widthIn(max = 132.dp) else Modifier.width(44.dp),
            contentPadding = PaddingValues(horizontal = 6.dp)) {
            val details = stringResource(R.string.game_details_title)
            Text(if (roomy) details else "Y", Modifier.semantics { contentDescription = details },
              color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
      if (hints) Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(28.dp * scale),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!recentOnly && feed.size > 1) Text("L2 / R2   " + stringResource(R.string.ui_carousel_letters),
          color = accent, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text("A   " + stringResource(R.string.ui_library_play), color = colors.onSurface,
          style = MaterialTheme.typography.labelMedium, maxLines = 1)
        Text("Y   " + stringResource(R.string.game_details_title),
          Modifier.clickable { openGame(game, info[game.uri]) }, color = colors.onSurface,
          style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CarouselCase(
  game: Game, disc: DiscInfo?, icon: ImageBitmap?, presentation: LibraryPresentation, revision: Int,
  selected: Boolean, focused: Boolean, perspective: Boolean, accent: Color, launching: Boolean, depth: () -> Float,
  modifier: Modifier, onClick: () -> Unit, onDetails: () -> Unit,
  haptics: Boolean, highlightFocus: Boolean,
) {
  val art = rememberGameCover(game, disc, presentation, revision)
  val bitmap = art?.bitmap
  val decoration = Modifier.drawWithContent {
    if (selected && launching) {
      drawContent()
      return@drawWithContent
    }
    val d = depth()
    val ratio = if (bitmap == null) 2f / 3f else bitmap.width.toFloat() / bitmap.height
    val w = minOf(size.width, size.height * ratio)
    val h = w / ratio
    val left = (size.width - w) / 2
    val top = (size.height - h) / 2
    val bottom = top + h
    val shadow = Brush.verticalGradient(listOf(Color.Black.copy(alpha = .35f), Color.Transparent),
      startY = bottom, endY = bottom + h * .06f)
    drawRect(shadow, Offset(left, bottom), Size(w, h * .06f))
    if (perspective) {
      val spine = w * .038f
      drawRect(Brush.horizontalGradient(listOf(Color(0xFF122635), Color(0xFF607D8B), Color(0xFF152633)),
        startX = left - spine, endX = left), Offset(left - spine, top + 1f), Size(spine, h - 2f))
      if (bitmap != null) {
        val strip = (bitmap.height / 12).coerceAtLeast(1)
        scale(1f, -1f, pivot = Offset(left, bottom)) {
          drawImage(bitmap, IntOffset(0, bitmap.height - strip), IntSize(bitmap.width, strip),
            IntOffset(left.roundToInt(), (bottom - h / 12).roundToInt()),
            IntSize(w.roundToInt().coerceAtLeast(1), (h / 12).roundToInt().coerceAtLeast(1)), alpha = .12f)
        }
      }
    }
    drawContent()
    val shade = minOf(.55f, .22f * minOf(1f, d) + .11f * (d - 1f).coerceAtLeast(0f))
    if (shade > 0) drawRect(Color.Black.copy(alpha = shade), Offset(left, top), Size(w, h))
    if (selected && !launching && (focused || !highlightFocus)) {
      val pen = 2.dp.toPx()
      val pad = pen * 1.35f
      val color = accent.copy(alpha = (1f - d).coerceIn(0f, 1f))
      if (!perspective) {
        drawRoundRect(color, Offset(left - pad, top - pad), Size(w + 2 * pad, h + 2 * pad),
          CornerRadius(4.dp.toPx()), style = Stroke(pen))
      } else {
        for (sx in listOf(-1, 1)) for (sy in listOf(-1, 1)) {
          val edge = Offset(center.x + sx * (w / 2 + pad), center.y + sy * (h / 2 + pad))
          drawLine(color, edge, edge - Offset(sx * w * .10f, 0f), pen)
          drawLine(color, edge, edge - Offset(0f, sy * w * .10f), pen)
        }
      }
    }
  }
  GameCover(icon, art, modifier.then(decoration).focusProperties { canFocus = false }
    .semantics { contentDescription = game.title; this.selected = selected }
    .combinedClickable(onClick = onClick, onLongClick = onDetails, hapticFeedbackEnabled = haptics),
    launchUri = game.uri.takeIf { selected }, placeholderTitle = game.title)
}

@Composable
private fun CarouselShelf(
  gameCount: Int, perspective: Boolean, coverSize: Int, pageAnchor: Int, stepDirection: Int,
  modifier: Modifier, bufferBefore: Int, bufferAfter: Int, accent: Color, speed: () -> Float,
  motionOffset: () -> Float, onDragStart: () -> Unit, onDrag: (Float) -> Unit, onMove: (Int) -> Unit,
  case: @Composable (Int, Modifier) -> Unit,
) {
  val move by rememberUpdatedState(onMove)
  val startDrag by rememberUpdatedState(onDragStart)
  val drag by rememberUpdatedState(onDrag)
  BoxWithConstraints(modifier.clipToBounds().drawWithContent {
    drawRect(Brush.radialGradient(listOf(accent.copy(alpha = if (perspective) .12f else .055f), Color.Transparent),
      center = Offset(size.width * (if (perspective) .29f else .5f), size.height * .5f),
      radius = size.width * .64f))
    drawContent()
  }) {
    val frontWidth = minOf(maxHeight * .585f, maxWidth * (if (perspective) .40f else .42f)) *
      when (coverSize) { 0 -> .80f; 2 -> 1.09f; else -> 1f }
    val ratio = maxWidth / frontWidth.coerceAtLeast(1.dp)
    val radius = if (perspective) (ratio * 1.65f).roundToInt().coerceIn(3, 8)
      else (ratio * .78f).roundToInt().coerceIn(2, 5)
    val first = if (perspective) 0 else -minOf((gameCount - 1) / 2, radius)
    val last = minOf(radius, gameCount - 1 - first.absoluteValue)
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
        layout(constraints.maxWidth, constraints.maxHeight) {
          val shift = motionOffset()
          val extent = constraints.maxWidth.toFloat()
          val fast = speed()
          for ((index, placeable) in placeables.withIndex()) {
            val depth = depths.first + index + shift
            val distanceOut = maxOf(first - depth, depth - last, 0f)
            if (distanceOut >= 1f) continue
            val wrap = ((depth - middle).absoluteValue - (gameCount - 1) / 2f).coerceIn(0f, 1f)
            val opacity = 1f - maxOf(wrap, distanceOut)
            if (opacity <= 0f) continue
            val pose = carouselPose(depth, extent, widthPx.toFloat(), perspective && gameCount > 1, fast)
            val left = pose.center - widthPx * .5f
            val top = (constraints.maxHeight - heightPx) * .5f
            placeable.placeWithLayer(left.roundToInt(), top.roundToInt(), -depth.absoluteValue) {
              transformOrigin = TransformOrigin.Center
              translationX = left - left.roundToInt()
              translationY = top - top.roundToInt()
              scaleX = pose.scale
              scaleY = pose.scale
              rotationY = pose.yaw
              cameraDistance = 3.2f * widthPx
              alpha = opacity
            }
          }
        }
      }
    }
  }
}

internal fun carouselDuration(perspective: Boolean, fast: Boolean) =
  if (fast) REPEAT_MS else if (perspective) 190 else 165

internal data class CarouselPose(val center: Float, val scale: Float, val yaw: Float)

/** All distances are expressed in front-cover widths. Pose is continuous at the focus plane. */
internal fun carouselPose(depth: Float, viewport: Float, front: Float, perspective: Boolean, speed: Float): CarouselPose {
  fun smooth(t: Float) = t * t * (3f - 2f * t)
  val d = depth.absoluteValue
  val a = d.coerceAtMost(1f)
  if (perspective) {
    val inset = minOf(viewport * .0625f, (viewport - front) * .5f)
    val origin = inset + front * .5f
    val scale = 1f / (1f + .367f * depth.coerceAtLeast(0f))
    val center = if (depth < 0f) origin + depth * 1.33f * front
      else viewport / 2 + (origin - viewport / 2 + depth * front * 1.0625f) * scale
    val yaw = if (depth < 0f) 16f else -24f - 3f * minOf(depth, 3f)
    return CarouselPose(center, scale, yaw * smooth(a) * (1f - .92f * speed.coerceIn(0f, 1f)))
  }
  // Integrate the changing width, so even halfway through a step two neighbours do not cross.
  fun integral(t: Float) = t * t * t * (1f - .5f * t)
  val b = (d - 1f).coerceIn(0f, 1f)
  val scale = 1f - .295f * smooth(a) - .13f * smooth(b)
  val offset = 1.055f * a - .295f * integral(a) + .76f * b - .13f * integral(b) +
    .63f * (d - 2f).coerceAtLeast(0f)
  return CarouselPose(viewport * .5f + (if (depth < 0f) -offset else offset) * front, scale, 0f)
}
