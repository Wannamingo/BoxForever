package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.GameSynopses
import com.rfandango.haku_x.data.LibraryOrganization
import com.rfandango.haku_x.data.LibraryPresentation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.cos
import kotlin.math.sin

/** Both drums share one cursor, including while switching views or resizing the window. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryDetailsView(
  games: List<Game>,
  info: Map<Uri, DiscInfo>,
  icons: Map<Uri, ImageBitmap>,
  unavailable: Set<Uri>,
  presentation: LibraryPresentation,
  coverRevision: Int,
  query: String,
  recentOnly: Boolean,
  launchGame: (Game) -> Unit,
  openGame: (Game, DiscInfo?) -> Unit,
  returningGame: String?,
  haptics: Boolean,
  gamepad: LibraryGamepad,
  navigationEnabled: Boolean,
  highlightFocus: Boolean,
  reel: Boolean,
  favorites: Set<String>,
  onIndex: (Int) -> Unit,
) {
  var selection by rememberSaveable { mutableStateOf(returningGame) }
  val count = games.size
  val looping = count >= 3
  val start = if (looping) count * 100 else 0
  val pages = start * 2 + count
  val order = remember(games) { games.map { it.uri } }
  val pager = key(query, recentOnly, order) {
    val index = remember { games.indexOfFirst { it.uri.toString() == selection }.coerceAtLeast(0) }
    rememberPagerState(initialPage = start + index, pageCount = { pages })
  }
  val index = pager.currentPage % count
  val game = games[index]
  val restored = remember(games, returningGame) { games.indexOfFirst { it.uri.toString() == returningGame } }
  val returnFocus = rememberLibraryReturnFocus(restored >= 0)
  var returned by remember(returningGame) { mutableStateOf(false) }
  LaunchedEffect(restored, pager) {
    if (!returned && restored >= 0) {
      pager.scrollToPage(start + restored)
      returned = true
    }
  }
  LaunchedEffect(game.uri, index) {
    selection = game.uri.toString()
    onIndex(index)
  }
  LaunchedEffect(pager, pager.settledPage) {
    if (looping && (pager.settledPage < 3 || pager.settledPage >= pages - 3)) {
      pager.scrollToPage(start + pager.settledPage % count)
    }
  }

  val scope = rememberCoroutineScope()
  var focused by remember { mutableStateOf(false) }
  var held by remember { mutableStateOf<Key?>(null) }
  var repeatJob by remember { mutableStateOf<Job?>(null) }
  fun release() {
    repeatJob?.cancel()
    repeatJob = null
    held = null
  }
  DisposableEffect(pager, navigationEnabled, focused, gamepad.connected, reel) {
    onDispose { release() }
  }
  fun turn(target: Int, repeat: Boolean = false, duration: Int = DRUM_STEP_MS) {
    if (!navigationEnabled || target !in 0 until pages || target == pager.targetPage) return
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      pager.animateScrollToPage(target, animationSpec = if (repeat) tween(DRUM_REPEAT_MS, easing = LinearEasing)
        else tween(duration))
    }
  }
  fun press(key: Key) {
    if (held == key || count == 1) return
    release()
    val step = if (key == Key.DirectionUp) -1 else 1
    held = key
    turn(pager.targetPage + step)
    repeatJob = scope.launch {
      delay(350)
      while (held == key && focused && gamepad.enabled) {
        turn(pager.targetPage + step, repeat = true)
        delay(DRUM_REPEAT_MS.toLong())
      }
    }
  }
  LibraryLetterNavigation(gamepad, games, navigationEnabled && !recentOnly, { pager.targetPage % count }) { target ->
    release()
    returnFocus.requestFocus()
    pager.requestScrollToPage(start + target)
  }
  LibraryStickSteps(gamepad, navigationEnabled && count > 1) { direction ->
    release()
    returnFocus.requestFocus()
    turn(pager.targetPage + direction, duration = if (gamepad.axis.absoluteValue > .65f) 110 else DRUM_STEP_MS)
  }

  fun details(item: Game) = openGame(item, info[item.uri])
  val active by rememberUpdatedState(navigationEnabled)
  val currentPager by rememberUpdatedState(pager)
  fun confirm(showDetails: Boolean) {
    release()
    val target = pager.targetPage
    val item = games[target % count]
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      // Register the exact front cover before handing off a launch during a step.
      if (pager.isScrollInProgress || pager.currentPage != target) {
        pager.scrollToPage(target)
        withFrameNanos { }
      }
      if (active && currentPager === pager && pager.currentPage == target) {
        if (showDetails) details(item) else launchGame(item)
      }
    }
  }
  val focusManager = LocalFocusManager.current
  val controls = Modifier.fillMaxSize().focusRequester(returnFocus).onFocusChanged { focused = it.isFocused }
    .onPreviewKeyEvent { e ->
      when (e.key) {
        Key.DirectionUp, Key.DirectionDown -> {
          if (e.type == KeyEventType.KeyUp || e.nativeKeyEvent.isCanceled) {
            if (held == e.key) release()
          } else if (navigationEnabled && e.nativeKeyEvent.repeatCount == 0) press(e.key)
          true
        }
        // Up and down wrap within the drum. Either horizontal direction returns to the toolbar.
        Key.DirectionLeft, Key.DirectionRight -> {
          if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0 && navigationEnabled) {
            release()
            focusManager.moveFocus(FocusDirection.Up)
          }
          true
        }
        Key.ButtonA, Key.DirectionCenter, Key.Enter, Key.ButtonY, Key.Menu -> {
          if (navigationEnabled && e.type == KeyEventType.KeyUp && !e.nativeKeyEvent.isCanceled)
            confirm(e.key == Key.ButtonY || e.key == Key.Menu)
          true
        }
        else -> false
      }
    }.focusable()

  val context = LocalContext.current
  val catalogue by produceState<Map<Long, GameSynopses.Entry>?>(null) { value = GameSynopses.load(context.cacheDir) }
  val disc = info[game.uri]
  val entry = catalogue?.get(disc?.titleId)
  val synopsis = entry?.overview ?: stringResource(if (catalogue == null) R.string.ui_description_loading
    else R.string.ui_description_unavailable)
  val genre = if (game.uri in unavailable) stringResource(R.string.library_source_offline)
    else entry?.genre?.takeIf { it.isNotBlank() } ?: stringResource(R.string.ui_description_title)
  val favorite = LibraryOrganization.key(disc) in favorites
  // Only keep the visible games and their immediate neighbours decoded. Reuse by URI across each step.
  val covers = mutableMapOf<Uri, CoverArtwork?>()
  for (offset in listOf(0, -1, 1)) {
    val near = games[Math.floorMod(index + offset, count)]
    if (near.uri !in covers) key(near.uri) {
      covers[near.uri] = rememberGameCover(near, info[near.uri], presentation, coverRevision)
    }
  }
  val art = covers[game.uri]
  val colors = MaterialTheme.colorScheme
  val tint by animateColorAsState(coverAccent(art?.bitmap, colors.primary), tween(175), label = "Cover light")
  val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
  val highlight = focused || !highlightFocus
  BoxWithConstraints(controls) {
    val hints = gamepad.connected && maxHeight >= 268.dp * scale && maxWidth >= 310.dp * scale
    val hintHeight = if (hints) 38.dp * scale else 0.dp
    val layout = drumLayout(maxWidth.value, (maxHeight - hintHeight).value.coerceAtLeast(0f), scale)
    Column(Modifier.fillMaxSize()) {
      Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().drawBehind {
        if (size.minDimension > 0) drawRect(Brush.radialGradient(
          listOf(tint.copy(alpha = .31f), Color.Transparent),
          center = Offset(size.width * (if (reel) .23f else .77f), size.height * .44f),
          radius = size.minDimension * .70f))
      }) {
        @Composable
        fun Caption(modifier: Modifier, title: Boolean) {
          DrumCaption(game, genre, synopsis, favorite, game.uri in unavailable, title, pager,
            modifier.focusProperties { canFocus = false }.clickable { details(game) })
        }
        if (reel) {
          ReelView(layout, games, pager, covers, icons, highlight, haptics, navigationEnabled,
            { turn(it) }, launchGame, ::details) { Caption(it, true) }
        } else {
          Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
              TitleArc(games, pager, highlight, haptics, navigationEnabled,
                Modifier.fillMaxWidth(layout.dialShare).fillMaxHeight(), { turn(it) }, launchGame, ::details)
              Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                val shape = RoundedCornerShape(6.dp)
                Crossfade(game.uri, Modifier.fillMaxSize(.88f).wrapContentSize().aspectRatio(2f / 3f)
                  .clip(shape).focusProperties { canFocus = false }
                  .semantics { contentDescription = game.title }
                  .combinedClickable(enabled = navigationEnabled, hapticFeedbackEnabled = haptics,
                    onClick = { launchGame(game) }, onLongClick = { details(game) }),
                  tween(135), label = "Arc cover") { uri ->
                  val title = remember(uri) { game.title }
                  GameCover(icons[uri], covers[uri], Modifier.fillMaxSize(), uri.takeIf { it == game.uri }, title)
                }
              }
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            Caption(Modifier.fillMaxWidth().height(layout.captionHeight.dp).padding(horizontal = 14.dp, vertical = 5.dp), false)
          }
        }
      }
      if (hints) DrumHints(hintHeight, !recentOnly && count > 1, { confirm(false) }, { confirm(true) })
    }
  }
}

/** A small sample is enough for the wash behind the cover. No work on animation frames. */
@Composable
private fun coverAccent(image: ImageBitmap?, fallback: Color): Color = remember(image, fallback) {
  if (image == null) return@remember fallback
  val bitmap = image.asAndroidBitmap()
  if (bitmap.config == android.graphics.Bitmap.Config.HARDWARE) return@remember fallback
  var best = fallback
  var score = .08f
  for (x in 1..5) for (y in 1..5) {
    val pixel = Color(bitmap.getPixel(x * bitmap.width / 6, y * bitmap.height / 6))
    val chroma = maxOf(pixel.red, pixel.green, pixel.blue) - minOf(pixel.red, pixel.green, pixel.blue)
    if (pixel.alpha > .8f && chroma > score) {
      best = pixel
      score = chroma
    }
  }
  best
}

@Composable
private fun DrumHints(height: Dp, letters: Boolean, launch: () -> Unit, details: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(Modifier.fillMaxWidth().height(height).padding(horizontal = 10.dp).drawBehind {
    drawLine(colors.outlineVariant, Offset.Zero, Offset(size.width, 0f))
  }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    if (letters) Text("L2 / R2  " + stringResource(R.string.ui_drum_letters), color = colors.primary,
      fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    else Spacer(Modifier.weight(1f))
    @Composable
    fun ButtonHint(button: String, text: String, color: Color, action: () -> Unit) {
      Row(Modifier.fillMaxHeight().focusProperties { canFocus = false }.clickable(onClick = action),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(18.dp).drawBehind { drawCircle(color) }, contentAlignment = Alignment.Center) {
          Text(button, color = colors.surface, fontSize = 11.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold)
        }
        Text(text, color = colors.onSurface, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    ButtonHint("A", stringResource(R.string.ui_library_play), colors.primary, launch)
    ButtonHint("Y", stringResource(R.string.game_details_title), colors.onSurface, details)
  }
}

@Composable
private fun DrumCaption(
  game: Game, genre: String, synopsis: String, favorite: Boolean, offline: Boolean,
  showTitle: Boolean, pager: PagerState, modifier: Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
  // Keep one text layer. Switching the copy at the midpoint prevents two paragraphs from overlapping.
  BoxWithConstraints(modifier.graphicsLayer {
    val fraction = pager.currentPageOffsetFraction
    alpha = 1f - 1.18f * fraction.absoluteValue
    translationY = -fraction * 9.dp.toPx()
  }) {
    val height = maxHeight.value / scale
    val width = maxWidth.value / scale
    val title = if (height < 136f) 17f else (width / 8.6f).coerceIn(19f, 27f)
    val titleLines = if (height >= 128f) 2 else 1
    val body = if (height < 90f) 13f else 15f
    val showGenre = height >= (if (showTitle) 94f else 50f) || offline
    val reserved = (if (showTitle) (title + 4f) * titleLines + 5 else 0f) + (if (showGenre) 22 else 0)
    val lines = ((height - reserved) / (body + 4)).toInt().coerceIn(1, if (showTitle) 7 else 5)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
      if (showGenre) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(genre.uppercase(), Modifier.weight(1f), fontSize = 12.sp, lineHeight = 16.sp,
          fontWeight = FontWeight.Bold, color = if (offline) colors.error else colors.primary,
          maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (favorite) Icon(Icons.Filled.Star, stringResource(R.string.library_favorites),
          modifier = Modifier.size(16.dp), tint = colors.primary)
      }
      if (showTitle) Text(game.title, fontSize = title.sp, lineHeight = (title + 4).sp, color = colors.onSurface,
        fontWeight = FontWeight.Bold, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
      Text(synopsis, fontSize = body.sp, lineHeight = (body + 4).sp, color = colors.onSurface,
        maxLines = lines, overflow = TextOverflow.Ellipsis)
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TitleArc(
  games: List<Game>, pager: PagerState, highlight: Boolean, haptics: Boolean, enabled: Boolean, modifier: Modifier,
  turn: (Int) -> Unit, launch: (Game) -> Unit, details: (Game) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
  val accent = if (highlight) colors.primary else colors.onSurfaceVariant
  BoxWithConstraints(modifier.clipToBounds()) {
    val font = minOf(maxWidth.value / 10.5f, maxHeight.value / 10.5f).coerceIn(15f, 23f)
    val pitch = maxOf(maxHeight / 4.65f, ((font + 3f) * 2 * scale + 2).dp).coerceAtMost(maxHeight).coerceAtLeast(1.dp)
    val pad = ((maxHeight - pitch) / 2).coerceAtLeast(0.dp)
    val labelWidth = maxWidth * .78f
    Canvas(Modifier.matchParentSize()) {
      if (size.minDimension <= 0f) return@Canvas
      val radius = maxOf(size.width * 1.11f, size.height * .98f)
      val center = Offset(size.width * .94f - radius, size.height / 2)
      val degrees = Math.toDegrees(kotlin.math.asin((size.height * .455f / radius).toDouble())).toFloat()
      val origin = center - Offset(radius, radius)
      val diameter = Size(radius * 2, radius * 2)
      drawArc(colors.outline, -degrees, degrees * 2, false, origin, diameter, style = Stroke(1.dp.toPx()))
      for (tick in -19..19) {
        val angle = Math.toRadians((tick * degrees / 19f).toDouble())
        val normal = Offset(cos(angle).toFloat(), sin(angle).toFloat())
        val start = center + normal * radius
        val length = if (tick % 5 == 0) 5.dp.toPx() else 2.dp.toPx()
        drawLine(colors.onSurfaceVariant.copy(alpha = .64f), start, start + normal * length, 1.dp.toPx())
      }
      val sweep = degrees * .22f
      drawArc(accent, -sweep, sweep * 2, false, origin, diameter, style = Stroke(2.2.dp.toPx()))
      drawCircle(accent, 3.5.dp.toPx(), center + Offset(radius, 0f))
    }
    VerticalPager(state = pager, modifier = Modifier.fillMaxSize(), userScrollEnabled = enabled,
      pageSize = PageSize.Fixed(pitch), contentPadding = PaddingValues(vertical = pad),
      horizontalAlignment = Alignment.Start, beyondViewportPageCount = 1) { page ->
      val item = games[page % games.size]
      val current = pager.currentPage == page
      val delta = page - pager.currentPage
      if (delta.absoluteValue <= 2 && (games.size != 3 || delta.absoluteValue <= 1)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
          val d = page - pager.currentPage - pager.currentPageOffsetFraction
          val focus = (1f - d.absoluteValue).coerceIn(0f, 1f)
          transformOrigin = TransformOrigin(.865f, .5f)
          scaleX = (.70f + .30f * focus) / if (current) 1f else .78f
          scaleY = scaleX
          rotationZ = d.coerceIn(-2.5f, 2.5f) * 12.5f
          translationX = -size.width * .022f * d * d
          alpha = arcOpacity(d, games.size)
        }.focusProperties { canFocus = false }.semantics { selected = current }
          .combinedClickable(enabled = enabled && arcOpacity(delta.toFloat(), games.size) > 0f, hapticFeedbackEnabled = haptics,
            onClick = { if (current) launch(item) else turn(page) },
            onLongClick = { details(item) }),
          contentAlignment = Alignment.CenterEnd) {
          val size = if (current) font else font * .78f
          Text(item.title, Modifier.padding(end = labelWidth * .17f).width(labelWidth),
            color = if (current) accent else colors.onSurface, textAlign = TextAlign.End,
            fontWeight = if (current) FontWeight.Bold else FontWeight.Medium, fontSize = size.sp,
            lineHeight = (size + 3f).sp, maxLines = if (current) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReelView(
  layout: DrumLayout, games: List<Game>, pager: PagerState,
  covers: Map<Uri, CoverArtwork?>, icons: Map<Uri, ImageBitmap>, highlight: Boolean,
  haptics: Boolean, enabled: Boolean, turn: (Int) -> Unit, launch: (Game) -> Unit, details: (Game) -> Unit,
  caption: @Composable (Modifier) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val accent = if (highlight) colors.primary else colors.onSurfaceVariant
  @Composable
  fun Film(modifier: Modifier) {
    BoxWithConstraints(modifier.clipToBounds()) {
      val height = minOf(maxHeight * .62f, maxWidth * 1.13f).coerceAtLeast(1.dp)
      val width = height * (2f / 3f)
      val pad = ((maxHeight - height) / 2).coerceAtLeast(0.dp)
      VerticalPager(state = pager, modifier = Modifier.fillMaxSize(), userScrollEnabled = enabled,
        pageSize = PageSize.Fixed(height), contentPadding = PaddingValues(vertical = pad),
        horizontalAlignment = Alignment.CenterHorizontally, beyondViewportPageCount = 1) { page ->
        val item = games[page % games.size]
        val current = page == pager.currentPage
        if ((page - pager.currentPage).absoluteValue <= 1) {
          GameCover(icons[item.uri], covers[item.uri], Modifier.width(width).fillMaxHeight()
            .graphicsLayer {
              val d = page - pager.currentPage - pager.currentPageOffsetFraction
              val pose = reelPose(d)
              rotationX = pose.angle
              scaleX = pose.scale
              scaleY = pose.verticalScale
              cameraDistance = pose.camera * size.height
              // Pager already supplies the unprojected displacement.
              translationY = (pose.center - d) * size.height
              alpha = pose.alpha
            }.clip(RoundedCornerShape(5.dp))
            .focusProperties { canFocus = false }
            .semantics { contentDescription = item.title; selected = current }
            .combinedClickable(enabled = enabled, hapticFeedbackEnabled = haptics,
              onClick = { if (current) launch(item) else turn(page) },
              onLongClick = { details(item) }),
            item.uri.takeIf { current }, item.title)
        }
      }
      Canvas(Modifier.matchParentSize()) {
        val x = width.toPx() / 2 + 5.dp.toPx()
        val y = height.toPx() / 2 + 6.dp.toPx()
        val edge = minOf(10.dp.toPx(), x / 3)
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
          val corner = center + Offset(sx * x, sy * y)
          drawLine(accent, corner, corner - Offset(sx * edge, 0f), 1.6.dp.toPx())
          drawLine(accent, corner, corner - Offset(0f, sy * edge), 1.6.dp.toPx())
        }
      }
    }
  }

  @Composable
  fun Neighbour(direction: Int) {
    val page = pager.currentPage + direction
    if (page !in 0 until pager.pageCount) {
      Spacer(Modifier.height(42.dp))
      return
    }
    val item = games[page % games.size]
    Row(Modifier.fillMaxWidth().height(42.dp).graphicsLayer {
      translationY = -pager.currentPageOffsetFraction * 12.dp.toPx()
      alpha = 1f - pager.currentPageOffsetFraction.absoluteValue
    }.focusProperties { canFocus = false }.clickable(enabled = enabled) { turn(page) },
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      Icon(if (direction < 0) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
        stringResource(if (direction < 0) R.string.ui_carousel_previous else R.string.ui_carousel_next),
        modifier = Modifier.size(18.dp), tint = colors.onSurfaceVariant)
      Text(item.title, fontSize = 13.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
  if (layout.stackedReel) {
    Column(Modifier.fillMaxSize()) {
      Film(Modifier.fillMaxWidth().fillMaxHeight(.56f))
      HorizontalDivider(Modifier.padding(horizontal = 12.dp))
      caption(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 14.dp, vertical = 4.dp))
    }
  } else Row(Modifier.fillMaxSize()) {
    Film(Modifier.fillMaxWidth(layout.reelShare).fillMaxHeight())
    Column(Modifier.weight(1f).fillMaxHeight().padding(end = 14.dp, start = 3.dp)) {
      val adjacent = layout.neighbours && games.size > 1
      if (adjacent) {
        Neighbour(-1)
        HorizontalDivider()
      }
      caption(Modifier.fillMaxWidth().weight(1f).padding(vertical = 5.dp))
      if (adjacent) {
        HorizontalDivider()
        Neighbour(1)
      }
    }
  }
}
