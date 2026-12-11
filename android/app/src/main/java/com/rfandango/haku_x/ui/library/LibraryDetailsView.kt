package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
  val restoredIndex = feed.indexOfFirst { it.uri.toString() == selection }.coerceAtLeast(0)
  val pager = key(query, recentOnly, feed.size) {
    rememberPagerState(initialPage = loopStart + restoredIndex, pageCount = { pages })
  }
  val selected = feed[pager.currentPage % feed.size]
  val returnIndex = feed.indexOfFirst { it.uri.toString() == returningGame }
  val returnFocus = rememberLibraryReturnFocus(returnIndex >= 0)
  LaunchedEffect(returnIndex, pager) { if (returnIndex >= 0) pager.scrollToPage(loopStart + returnIndex) }
  val scope = rememberCoroutineScope()
  LibraryLetterNavigation(gamepad, feed, navigationEnabled && !recentOnly, current = { pager.targetPage % feed.size }) { target ->
    returnFocus.requestFocus()
    pager.requestScrollToPage(loopStart + target)
  }
  LibraryStickSteps(gamepad, navigationEnabled && feed.size > 1) { direction ->
    returnFocus.requestFocus()
    val target = (pager.targetPage + direction).coerceIn(0, pages - 1)
    if (target != pager.targetPage) scope.launch { pager.scrollToPage(target) }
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
  val coverShape = RoundedCornerShape(5.dp)
  var wheelAnchor by remember { mutableStateOf<Offset?>(null) }
  var backgroundOrigin by remember { mutableStateOf(Offset.Zero) }

  fun handleGameActionKey(event: KeyEvent): Boolean = when (event.key) {
    Key.ButtonA, Key.DirectionCenter, Key.Enter -> {
      if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) launchGame(selected)
      true
    }
    Key.ButtonY, Key.Menu -> {
      if (event.type == KeyEventType.KeyUp) openGame(selected, info[selected.uri])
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
            drawPath(inner, colors.primary.copy(alpha = if (focused) .85f else .62f), style = Stroke(8.dp.toPx()))
            drawPath(outer, colors.primary.copy(alpha = if (focused) 1f else .84f), style = Stroke(10.dp.toPx()))
          }
          .focusRequester(returnFocus).onFocusChanged { focused = it.isFocused }
          .onPreviewKeyEvent { event ->
            when (event.key) {
              Key.DirectionUp, Key.DirectionDown -> {
                if (event.type == KeyEventType.KeyDown) {
                  val direction = if (event.key == Key.DirectionUp) -1 else 1
                  val target = (pager.targetPage + direction).coerceIn(0, pages - 1)
                  if (target != pager.targetPage) scope.launch { pager.animateScrollToPage(target) }
                }
                true
              }
              else -> handleGameActionKey(event)
            }
          }.focusable(),
        contentAlignment = Alignment.Center,
      ) {
        val visibleRows = if (maxHeight >= 290.dp) 5.7f else 3.4f
        val rowHeight = (maxHeight / visibleRows).coerceIn(1.dp, 72.dp)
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
                rotationZ = distance.coerceIn(-2.5f, 2.5f) * 8f
                scaleX = 1f - .18f * depth
                scaleY = scaleX
                translationX = size.width * (.095f - .18f * depth * depth)
                alpha = 1f - .69f * depth
              }.padding(horizontal = maxWidth * .18f)
                .libraryCardFeedback(highlightFocus, active && focused, 1.035f)
                .focusProperties { canFocus = false }
                .semantics { this.selected = active }
                .combinedClickable(
                  hapticFeedbackEnabled = haptics,
                  onClick = {
                    if (active) launchGame(game)
                    else scope.launch { pager.animateScrollToPage(index) }
                  },
                  onLongClick = { openGame(game, info[game.uri]) },
                ),
              contentAlignment = Alignment.Center,
            ) {
              Text(game.title,
                style = if (active) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = if (active) colors.primary else colors.onSurface,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
  }

  @Composable
  fun DetailsPane(modifier: Modifier) {
    val disc = info[selected.uri]
    key(selected.uri) {
      var focused by remember { mutableStateOf(false) }
      BoxWithConstraints(modifier.clip(shape).background(colors.surfaceContainer.copy(alpha = if (dark) .76f else 1f)),
        contentAlignment = Alignment.Center) {
        val offline = selected.uri in unavailable
        val artworkHeight = (maxHeight - if (offline) 48.dp else 28.dp).coerceAtLeast(0.dp)
        val artworkWidth = minOf((maxWidth - 28.dp).coerceAtLeast(0.dp), artworkHeight * (2f / 3f))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
          horizontalAlignment = Alignment.CenterHorizontally) {
          GameCover(selected, disc, icons[selected.uri], presentation, coverRevision,
            Modifier.width(artworkWidth).aspectRatio(2f / 3f)
              .libraryCardFeedback(highlightFocus, focused, 1.035f).clip(coverShape)
              .then(if (focused && highlightFocus) Modifier.border(3.dp, colors.primary, coverShape) else Modifier)
              .onFocusChanged { focused = it.isFocused }
              .onPreviewKeyEvent(::handleGameActionKey)
              .semantics { contentDescription = selected.title }
              .combinedClickable(
                onClickLabel = stringResource(R.string.ui_library_play),
                onLongClickLabel = stringResource(R.string.game_details_title),
                hapticFeedbackEnabled = haptics,
                onClick = { launchGame(selected) },
                onLongClick = { openGame(selected, disc) },
              ))
          if (offline) Text(stringResource(R.string.library_source_offline),
            style = MaterialTheme.typography.bodySmall)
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
    val content = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 4.dp)
    if (maxWidth >= 480.dp || (maxWidth >= 320.dp && maxWidth >= maxHeight * 1.5f)) {
      Row(content, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GamePicker(Modifier.weight(.39f).fillMaxHeight())
        DetailsPane(Modifier.weight(.61f).fillMaxHeight())
      }
    } else {
      Column(content, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GamePicker(Modifier.weight(.4f).fillMaxWidth())
        DetailsPane(Modifier.weight(.6f).fillMaxWidth())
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
