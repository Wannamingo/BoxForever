package com.rfandango.haku_x.ui.library

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryArtwork
import com.rfandango.haku_x.data.LibraryPresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GameCover(game: Game, disc: DiscInfo?, icon: ImageBitmap?, preferences: LibraryPresentation,
  revision: Int, modifier: Modifier = Modifier, launchSource: Boolean = true, showPlaceholderTitle: Boolean = false) {
  GameCover(icon, rememberGameCover(game, disc, preferences, revision), modifier,
    game.uri.takeIf { launchSource }, game.title.takeIf { showPlaceholderTitle })
}

internal data class CoverArtwork(val bitmap: ImageBitmap?, val custom: Boolean)

/** Null while the current title's lookup is in progress. */
@Composable
internal fun rememberGameCover(game: Game, disc: DiscInfo?, preferences: LibraryPresentation, revision: Int): CoverArtwork? {
  val context = LocalContext.current
  val titleId = disc?.titleId ?: 0L
  val cover by key(game.uri, disc?.version, titleId, revision) {
    produceState<CoverArtwork?>(null) {
      val custom = withContext(Dispatchers.IO) {
        preferences.customCover(game, disc)?.let { BitmapFactory.decodeFile(it.path) }
      }
      val image = custom ?: LibraryArtwork.load(context, titleId)
      value = CoverArtwork(image?.asImageBitmap(), custom != null)
    }
  }
  return cover
}

@Composable
internal fun GameCover(icon: ImageBitmap?, artwork: CoverArtwork?, modifier: Modifier = Modifier,
  launchUri: Uri? = null, placeholderTitle: String? = null, preview: Boolean = false) {
  val cover = artwork?.bitmap
  val transition = LocalLibraryLaunchTransition.current
  val locate = if (transition != null && launchUri != null) {
    val source = remember(transition, launchUri, preview) { LibraryCoverSource(preview) }
    SideEffect {
      source.icon = icon
      source.artwork = artwork
      source.placeholderTitle = placeholderTitle
    }
    DisposableEffect(transition, launchUri, source) {
      transition.register(launchUri, source)
      onDispose { transition.unregister(launchUri, source) }
    }
    val moving = transition.active?.let { it.source === source && it.coverInOverlay } == true
    Modifier.onGloballyPositioned { source.coordinates = it }
      .then(if (moving) Modifier.alpha(0f) else Modifier)
  } else Modifier
  Box(modifier.then(locate).clip(RoundedCornerShape(3.dp))
    .then(if (cover == null) Modifier.background(MaterialTheme.colorScheme.surfaceContainer) else Modifier),
    contentAlignment = Alignment.Center) {
    when {
      cover != null -> Image(cover, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
      icon != null -> Image(icon, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(.8f))
      else -> Column(Modifier.fillMaxSize().padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
        val monochrome = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
        Image(painterResource(R.drawable.bf_library_icon), contentDescription = null,
          modifier = Modifier.fillMaxWidth(.32f).aspectRatio(1f), alpha = .62f, colorFilter = monochrome)
        if (placeholderTitle != null) Text(placeholderTitle, Modifier.clearAndSetSemantics {},
          color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
          textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}
