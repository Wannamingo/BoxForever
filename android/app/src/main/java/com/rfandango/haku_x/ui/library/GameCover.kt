package com.rfandango.haku_x.ui.library

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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
  revision: Int, modifier: Modifier = Modifier, launchSource: Boolean = true) {
  GameCover(icon, rememberGameCover(game, disc, preferences, revision), modifier,
    game.uri.takeIf { launchSource })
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
internal fun GameCover(icon: ImageBitmap?, artwork: CoverArtwork?, modifier: Modifier = Modifier, launchUri: Uri? = null) {
  val cover = artwork?.bitmap
  val transition = LocalLibraryLaunchTransition.current
  val locate = if (transition != null && launchUri != null) {
    val source = remember(transition, launchUri) { LibraryCoverSource() }
    SideEffect {
      source.icon = icon
      source.artwork = artwork
    }
    DisposableEffect(transition, launchUri, source) {
      transition.register(launchUri, source)
      onDispose { transition.unregister(launchUri, source) }
    }
    val moving = transition.active?.let { it.source === source && it.coverInOverlay } == true
    Modifier.onGloballyPositioned { source.coordinates = it }
      .then(if (moving) Modifier.alpha(0f) else Modifier)
  } else Modifier
  val colors = MaterialTheme.colorScheme
  val shell = RoundedCornerShape(5.dp)
  Box(modifier.then(locate).clip(shell).background(colors.secondaryContainer).border(1.dp, colors.outlineVariant, shell)
    .padding(horizontal = 5.dp, vertical = 3.dp)) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)).background(colors.surfaceVariant),
      contentAlignment = Alignment.Center) {
      when {
        cover != null -> Image(cover, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        icon != null -> Image(icon, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(.8f))
        else -> Image(painterResource(R.drawable.bf_library_icon), contentDescription = null, modifier = Modifier.fillMaxSize(.4f))
      }
    }
  }
}
