package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.rfandango.haku_x.data.GameSynopses
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryPresentation
import com.rfandango.haku_x.ui.theme.appInDarkTheme
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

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
) {
  var selection by rememberSaveable { mutableStateOf<String?>(null) }
  val feed = games
  val looping = feed.size >= 3
  val loopStart = if (looping) feed.size * 100 else 0
  val pages = if (looping) loopStart * 2 + feed.size else feed.size
  val pager = key(query, recentOnly, feed.size) {
    val restoredIndex = remember { feed.indexOfFirst { it.uri.toString() == selection }.coerceAtLeast(0) }
    rememberPagerState(initialPage = loopStart + restoredIndex, pageCount = { pages })
  }
  // Start the artwork transition with the step and use the same destination for A/Y.
  val selected = feed[pager.targetPage % feed.size]
  val returnIndex = remember(feed, returningGame) { feed.indexOfFirst { it.uri.toString() == returningGame } }
  val returnFocus = rememberLibraryReturnFocus(returnIndex >= 0)
  var returned by remember(returningGame) { mutableStateOf(false) }
  LaunchedEffect(returnIndex, pager) {
    if (!returned && returnIndex >= 0) {
      pager.scrollToPage(loopStart + returnIndex)
      returned = true
    }
  }
  val scope = rememberCoroutineScope()
  var textOnly by rememberSaveable { mutableStateOf(false) }
  // The target advances immediately even if the previous 140 ms step hasn't finished.
  fun turn(target: Int, fast: Boolean = false) {
    if (target !in 0 until pages || target == pager.targetPage) return
    scope.launch { pager.animateScrollToPage(target, animationSpec = tween(if (fast) 96 else 140)) }
  }
  LibraryLetterNavigation(gamepad, feed, navigationEnabled && !recentOnly, current = { pager.targetPage % feed.size }) { target ->
    returnFocus.requestFocus()
    pager.requestScrollToPage(loopStart + target)
  }
  LibraryStickSteps(gamepad, navigationEnabled && feed.size > 1) { direction ->
    returnFocus.requestFocus()
    val target = (pager.targetPage + direction).coerceIn(0, pages - 1)
    turn(target, fast = true)
  }
  LaunchedEffect(pager, pager.settledPage) {
    val index = pager.settledPage % feed.size
    selection = feed[index].uri.toString()
    if (looping && (pager.settledPage < 2 || pager.settledPage >= pages - 2)) {
      pager.scrollToPage(loopStart + index)
    }
  }
  val colors = MaterialTheme.colorScheme
  val dark = appInDarkTheme()
  val shape = RoundedCornerShape(12.dp)
  val context = LocalContext.current
  val fontScale = LocalDensity.current.fontScale
  val catalogue by produceState<Map<Long, GameSynopses.Entry>?>(null) {
    value = GameSynopses.load(context.cacheDir)
  }
  var wheelAnchor by remember { mutableStateOf<Offset?>(null) }
  var backgroundOrigin by remember { mutableStateOf(Offset.Zero) }

  fun handleGameActionKey(event: KeyEvent): Boolean = when (event.key) {
    Key.ButtonX -> {
      if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) textOnly = !textOnly
      true
    }
    Key.ButtonA, Key.DirectionCenter, Key.Enter -> {
      if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) launchGame(selected)
      true
    }
    Key.ButtonY, Key.Menu -> {
      if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) {
        openGame(selected, info[selected.uri])
      }
      true
    }
    else -> false
  }

  @Composable
  fun GamePicker(modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
      BoxWithConstraints(
        Modifier.fillMaxWidth().weight(1f)
          .onGloballyPositioned {
            wheelAnchor = it.positionInRoot() + Offset(
              it.size.width * (DRUM_OUTER + .75f * DRUM_BOW),
              it.size.height / 2f,
            )
          }
          .clip(TitleDrumShape)
          .background(Brush.horizontalGradient(listOf(
            colors.surfaceContainerLowest, colors.surfaceContainerLow, colors.surfaceContainer,
          )))
          .drawBehind {
            val inner = Path().apply {
              moveTo(size.width * DRUM_INNER, 0f)
              drumEdge(size.width, size.height, DRUM_INNER)
            }
            val outer = Path().apply {
              moveTo(size.width * DRUM_OUTER, 0f)
              drumEdge(size.width, size.height, DRUM_OUTER)
            }
            val rim = (size.width * .011f).coerceIn(1.dp.toPx(), 4.dp.toPx())
            drawPath(inner, colors.primary.copy(alpha = if (focused) .72f else .36f), style = Stroke(rim))
            drawPath(outer, colors.primary.copy(alpha = if (focused) 1f else .84f), style = Stroke(rim * 1.65f))
          }
          .focusRequester(returnFocus).onFocusChanged { focused = it.isFocused }
          .onPreviewKeyEvent { event ->
            when (event.key) {
              Key.DirectionUp, Key.DirectionDown -> {
                if (event.type == KeyEventType.KeyDown) {
                  val direction = if (event.key == Key.DirectionUp) -1 else 1
                  val target = (pager.targetPage + direction).coerceIn(0, pages - 1)
                  turn(target, fast = event.nativeKeyEvent.repeatCount > 0)
                }
                true
              }
              else -> handleGameActionKey(event)
            }
          }.focusable(),
        contentAlignment = Alignment.Center,
      ) {
        val titleSize = (maxWidth.value / 14f).coerceIn(14f, 22f)
        val line = titleSize + 4f
        val minimum = maxOf(44f, 2 * line * fontScale + 6f).dp
        val visibleRows = if (maxHeight >= minimum * 5.2f) 5.5f else 3.35f
        val rowHeight = (maxHeight / visibleRows).coerceIn(minimum, maxOf(76.dp, minimum))
          .coerceAtMost(maxHeight).coerceAtLeast(1.dp)
        // The drum rotates behind a fixed reading window. Its border never scales with the title.
        Canvas(Modifier.fillMaxWidth().height(rowHeight)) {
          drawRect(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.primary.copy(.16f))))
          val bar = if (focused && highlightFocus) 2.dp.toPx() else 1.dp.toPx()
          val tint = colors.primary.copy(if (focused && highlightFocus) .96f else .48f)
          drawRect(tint, size = Size(size.width, bar))
          drawRect(tint, topLeft = Offset(0f, size.height - bar), size = Size(size.width, bar))
        }
        key(pager) {
          VerticalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            pageSize = PageSize.Fixed(rowHeight),
            contentPadding = PaddingValues(vertical = ((maxHeight - rowHeight) / 2).coerceAtLeast(0.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) { index ->
            val game = feed[index % feed.size]
            val active = index == pager.currentPage
            Box(
              Modifier.fillMaxWidth().fillMaxHeight().graphicsLayer {
                val distance = index - pager.currentPage - pager.currentPageOffsetFraction
                val depth = (distance.absoluteValue / 2.5f).coerceIn(0f, 1f)
                rotationZ = distance.coerceIn(-2.5f, 2.5f) * 7f
                scaleX = 1f - .18f * depth
                scaleY = scaleX
                translationX = size.width * (.095f - .18f * depth * depth)
                alpha = 1f - .62f * depth
              }.padding(horizontal = maxWidth * .18f)
                .focusProperties { canFocus = false }
                .semantics { this.selected = active }
                .combinedClickable(
                  hapticFeedbackEnabled = haptics,
                  onClick = {
                    if (active && game.uri == selected.uri) launchGame(game)
                    else turn(index)
                  },
                  onLongClick = { openGame(game, info[game.uri]) },
                ),
              contentAlignment = Alignment.Center,
            ) {
              Text(game.title,
                fontSize = titleSize.sp, lineHeight = line.sp, fontWeight = FontWeight.SemiBold,
                color = if (active) colors.primary else colors.onSurface,
                textAlign = TextAlign.Center, maxLines = if (rowHeight >= minimum) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
  }

  @Composable
  fun DetailsPane(modifier: Modifier) {
    val disc = info[selected.uri]
    val offline = selected.uri in unavailable
    val art = rememberGameCover(selected, disc, presentation, coverRevision)
    val entry = catalogue?.get(disc?.titleId)
    val synopsis = entry?.overview ?: stringResource(if (catalogue == null) R.string.ui_description_loading
      else R.string.ui_description_unavailable)
    val showCoverLabel = stringResource(R.string.ui_drum_cover)
    val showTextLabel = stringResource(R.string.ui_description_title)
    // Keep controller focus on the drum when the artwork or orientation changes.
    BoxWithConstraints(modifier.clip(shape).background(colors.surfaceContainerLowest.copy(alpha = if (dark) .82f else 1f))) {
      val together = maxWidth >= 350.dp * fontScale && maxHeight >= 168.dp * fontScale
      val inset = if (maxWidth < 220.dp || maxHeight < 240.dp) 4.dp else 10.dp
      val width = minOf((maxHeight - inset * 2 - if (together) 0.dp else 36.dp) * (2f / 3f),
        if (together) maxWidth * .42f else maxWidth - inset * 2).coerceAtLeast(1.dp)
      val lines = ((maxHeight.value - inset.value * 2 - 46 * fontScale) / (20 * fontScale)).toInt().coerceIn(1, 16)
      Column(Modifier.fillMaxSize().padding(inset), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
          verticalAlignment = Alignment.CenterVertically) {
          if (!textOnly) {
            Crossfade(selected.uri, Modifier.width(width).aspectRatio(2f / 3f)
              .focusProperties { canFocus = false }
              .semantics { contentDescription = selected.title }
              .combinedClickable(
                onClickLabel = stringResource(R.string.ui_library_play),
                onLongClickLabel = stringResource(R.string.game_details_title),
                hapticFeedbackEnabled = haptics,
                onClick = { launchGame(selected) },
                onLongClick = { openGame(selected, disc) },
              ), tween(120), label = "Drum artwork") { uri ->
              val current = uri == selected.uri
              val previous = remember(uri) { mutableStateOf(art) }
              val icon = remember(uri) { mutableStateOf(icons[uri]) }
              val title = remember(uri) { selected.title }
              if (current) SideEffect { previous.value = art; icon.value = icons[uri] }
              GameCover(if (current) icons[uri] else icon.value, if (current) art else previous.value,
                Modifier.fillMaxSize(), uri.takeIf { current }, title)
            }
          }
          if (together || textOnly) {
            Column(Modifier.weight(1f).focusProperties { canFocus = false }
              .clickable { openGame(selected, disc) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
              if (together && !textOnly) Text(selected.title, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
              if (offline) OfflineGameLabel()
              else if (!entry?.genre.isNullOrBlank() && lines >= 5) Text(entry.genre, color = colors.primary,
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
              Crossfade(synopsis, Modifier.weight(1f, fill = false), tween(120), label = "Drum synopsis") {
                Text(it, color = colors.onSurface, fontSize = 14.sp, lineHeight = 20.sp,
                  maxLines = lines, overflow = TextOverflow.Ellipsis)
              }
              Text("Y  " + stringResource(R.string.game_details_title), color = colors.primary,
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
        if (!together || textOnly) {
          val label = if (textOnly) showCoverLabel else showTextLabel
          Row(Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(8.dp))
            .background(colors.primaryContainer).focusProperties { canFocus = false }
            .clickable { textOnly = !textOnly }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
            // Keep a visible launch source while the synopsis occupies the artwork pane.
            if (textOnly) GameCover(icons[selected.uri], art, Modifier.size(20.dp, 30.dp), selected.uri)
            Text(if (offline && !textOnly) stringResource(R.string.library_source_offline) else "X  " + label,
              color = if (offline && !textOnly) colors.error else colors.primary, style = MaterialTheme.typography.labelLarge,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
  }

  BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { backgroundOrigin = it.positionInRoot() }) {
    if (dark) {
      val artwork = ImageBitmap.imageResource(R.drawable.library_drum_background)
      Canvas(Modifier.matchParentSize().clipToBounds()) {
        val anchor = wheelAnchor?.minus(backgroundOrigin) ?: Offset(size.width * .38f, size.height * .55f)
        val titleY = anchor.y.coerceIn(0f, size.height)
        // Keep the viewport covered even when the drum sits above the details in portrait.
        val scale = maxOf(
          size.width / artwork.width,
          titleY / (artwork.height * WAVE_BAND_CENTERS.min()),
          (size.height - titleY) / (artwork.height * (1f - WAVE_BAND_CENTERS.max())),
        )
        val width = (artwork.width * scale).roundToInt().coerceAtLeast(1)
        val height = (artwork.height * scale).roundToInt().coerceAtLeast(1)
        val left = ((size.width - width) / 2).roundToInt()
        val sampleX = ((anchor.x - left) / width * 32).coerceIn(0f, WAVE_BAND_CENTERS.lastIndex.toFloat())
        val earlier = sampleX.toInt()
        val later = (earlier + 1).coerceAtMost(WAVE_BAND_CENTERS.lastIndex)
        val bandCenter = WAVE_BAND_CENTERS[earlier] +
          (WAVE_BAND_CENTERS[later] - WAVE_BAND_CENTERS[earlier]) * (sampleX - earlier)
        drawImage(
          artwork,
          dstOffset = IntOffset(left, (titleY - height * bandCenter).roundToInt()),
          dstSize = IntSize(width, height),
          alpha = .78f,
        )
      }
    }
    val layout = drumLayout(maxWidth.value, maxHeight.value, fontScale)
    val gap = layout.gap.dp
    val content = Modifier.fillMaxSize().padding(horizontal = gap, vertical = 4.dp)
    // Pager and selection live above this branch. Rotating must not recreate them.
    val previousStacked = remember { mutableStateOf(layout.stacked) }
    LaunchedEffect(layout.stacked) {
      if (previousStacked.value != layout.stacked && highlightFocus && navigationEnabled) {
        withFrameNanos { }
        returnFocus.requestFocus()
      }
      previousStacked.value = layout.stacked
    }
    if (!layout.stacked) {
      Row(content, horizontalArrangement = Arrangement.spacedBy(gap)) {
        GamePicker(Modifier.weight(layout.wheelShare).fillMaxHeight())
        DetailsPane(Modifier.weight(1f - layout.wheelShare).fillMaxHeight())
      }
    } else {
      Column(content, verticalArrangement = Arrangement.spacedBy(gap)) {
        GamePicker(Modifier.weight(layout.wheelShare).fillMaxWidth())
        DetailsPane(Modifier.weight(1f - layout.wheelShare).fillMaxWidth())
      }
    }
  }
}

private const val DRUM_INNER = .045f
private const val DRUM_OUTER = .78f
private const val DRUM_BOW = .24f

// Vertical centers of the green strands in library_drum_background, sampled every 1/32 of its width.
private val WAVE_BAND_CENTERS = floatArrayOf(
  .526f, .548f, .557f, .562f, .560f, .551f, .542f, .532f, .525f, .519f,
  .520f, .520f, .529f, .539f, .547f, .558f, .562f, .561f, .547f, .538f,
  .523f, .516f, .520f, .529f, .531f, .535f, .542f, .547f, .560f, .565f,
)

private val TitleDrumShape = GenericShape { size, _ ->
  moveTo(size.width * DRUM_INNER, 0f)
  lineTo(size.width * DRUM_OUTER, 0f)
  drumEdge(size.width, size.height, DRUM_OUTER)
  lineTo(size.width * DRUM_INNER, size.height)
  drumEdge(size.width, size.height, DRUM_INNER, reverse = true)
  close()
}

private fun Path.drumEdge(width: Float, height: Float, start: Float, reverse: Boolean = false) {
  val bow = width * (start + DRUM_BOW)
  if (reverse) cubicTo(bow, height * .71f, bow, height * .29f, width * start, 0f)
  else cubicTo(bow, height * .29f, bow, height * .71f, width * start, height)
}
