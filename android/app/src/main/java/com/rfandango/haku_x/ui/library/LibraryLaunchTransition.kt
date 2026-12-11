package com.rfandango.haku_x.ui.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import com.rfandango.haku_x.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

internal val LocalLibraryLaunchTransition = staticCompositionLocalOf<LibraryLaunchTransition?> { null }

internal class LibraryCoverSource {
  var coordinates: LayoutCoordinates? = null
  var icon: ImageBitmap? = null
  var artwork: CoverArtwork? = null
}

/** Freeze the selected cover before the library scrolls or the launch dialog closes. */
internal class LibraryLaunchTransition {
  class Run(val origin: Rect, val icon: ImageBitmap?, val artwork: CoverArtwork?, val source: LibraryCoverSource) {
    val centered = CompletableDeferred<Unit>()
    val black = CompletableDeferred<Unit>()
    var coverInOverlay by mutableStateOf(false)
    var leaving by mutableStateOf(false)
      private set

    suspend fun finish() {
      // Launch can continue even if the activity stops drawing during preparation.
      withTimeoutOrNull(1200L) { centered.await() }
      leaving = true
      withTimeoutOrNull(500L) { black.await() }
    }
  }

  private val sources = mutableMapOf<Uri, MutableList<LibraryCoverSource>>()
  var active by mutableStateOf<Run?>(null)
    private set

  fun register(uri: Uri, source: LibraryCoverSource) {
    sources.getOrPut(uri) { mutableListOf() }.add(source)
  }

  fun unregister(uri: Uri, source: LibraryCoverSource) {
    val entries = sources[uri] ?: return
    entries.remove(source)
    if (entries.isEmpty()) sources.remove(uri)
  }

  fun begin(uri: Uri): Run? {
    val source = sources[uri]?.lastOrNull { it.coordinates?.isAttached == true } ?: return null
    val coordinates = source.coordinates ?: return null
    val topLeft = coordinates.positionInWindow()
    val bottomRight = coordinates.localToWindow(Offset(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
    if (!topLeft.x.isFinite() || !topLeft.y.isFinite() || !bottomRight.x.isFinite() || !bottomRight.y.isFinite() ||
      bottomRight.x <= topLeft.x || bottomRight.y <= topLeft.y) return null
    return Run(Rect(topLeft, bottomRight), source.icon, source.artwork, source).also { active = it }
  }

  fun clear(run: Run?) {
    if (active === run) active = null
  }
}

internal fun centeredLaunchCover(viewport: Size, origin: Rect): Rect {
  val aspect = origin.width / origin.height
  val height = maxOf(viewport.height * .76f, origin.height * 1.12f)
    .coerceAtMost(minOf(viewport.height * .94f, viewport.width * .9f / aspect))
  val width = height * aspect
  return Rect(Offset((viewport.width - width) / 2f, (viewport.height - height) / 2f), Size(width, height))
}

@Composable
internal fun LibraryLaunchOverlay(run: LibraryLaunchTransition.Run, showProgress: Boolean, onCancel: () -> Unit) {
  val move = remember(run) { Animatable(0f) }
  val fade = remember(run) { Animatable(1f) }
  var windowOrigin by remember(run) { mutableStateOf<Offset?>(null) }
  LaunchedEffect(run) {
    snapshotFlow { windowOrigin }.first { it != null }
    run.coverInOverlay = true
    move.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
    run.centered.complete(Unit)
  }
  LaunchedEffect(run, run.leaving) {
    if (run.leaving) {
      fade.animateTo(0f, tween(140))
      withFrameNanos { }
      run.black.complete(Unit)
    }
  }
  BackHandler(onBack = onCancel)
  Box(Modifier.fillMaxSize()
    .clipToBounds()
    .onGloballyPositioned { windowOrigin = it.positionInWindow() }
    .drawBehind { drawRect(Color.Black.copy(alpha = move.value)) }
    .pointerInput(run) {
      awaitPointerEventScope {
        // Consume taps behind the overlay and allow its own cancel button to handle theirs.
        while (true) awaitPointerEvent(PointerEventPass.Main).changes.forEach { it.consume() }
      }
    }) {
    windowOrigin?.let { window ->
      Layout(content = { GameCover(run.icon, run.artwork, Modifier.fillMaxSize()) }) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val origin = run.origin.translate(-window)
        val bounds = lerp(origin, centeredLaunchCover(Size(width.toFloat(), height.toFloat()), origin), move.value)
        val cover = children.single().measure(Constraints.fixed(bounds.width.roundToInt().coerceAtLeast(1),
          bounds.height.roundToInt().coerceAtLeast(1)))
        layout(width, height) {
          cover.placeWithLayer(bounds.left.roundToInt(), bounds.top.roundToInt()) { alpha = fade.value }
        }
      }
    }
    if (showProgress && !run.leaving) Column(Modifier.align(Alignment.BottomCenter),
      horizontalAlignment = Alignment.CenterHorizontally) {
      CircularProgressIndicator(color = Color.White)
      TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel), color = Color.White) }
    }
  }
}
