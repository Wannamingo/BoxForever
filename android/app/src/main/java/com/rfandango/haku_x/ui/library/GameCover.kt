package com.rfandango.haku_x.ui.library

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rfandango.haku_x.data.DiscInfo
import com.rfandango.haku_x.data.Game
import com.rfandango.haku_x.data.LibraryArtwork
import com.rfandango.haku_x.data.LibraryPresentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GameCover(game: Game, disc: DiscInfo?, icon: ImageBitmap?, preferences: LibraryPresentation,
  revision: Int, modifier: Modifier = Modifier) {
  GameCover(game, icon, rememberGameCover(game, disc, preferences, revision), modifier)
}

internal data class CoverArtwork(val bitmap: ImageBitmap?, val custom: Boolean)

/** Null while the current title's lookup is in progress. */
@Composable
internal fun rememberGameCover(game: Game, disc: DiscInfo?, preferences: LibraryPresentation, revision: Int,
  includeAutomatic: Boolean = true): CoverArtwork? {
  val cache = LocalContext.current.cacheDir
  val titleId = disc?.titleId ?: 0L
  val cover by key(game.uri, disc?.version, titleId, revision, includeAutomatic) {
    produceState<CoverArtwork?>(null) {
      val custom = withContext(Dispatchers.IO) {
        preferences.customCover(game, disc)?.let { BitmapFactory.decodeFile(it.path) }
      }
      val image = custom ?: if (includeAutomatic) LibraryArtwork.load(cache, titleId) else null
      value = CoverArtwork(image?.asImageBitmap(), custom != null)
    }
  }
  return cover
}

@Composable
internal fun GameCover(game: Game, icon: ImageBitmap?, artwork: CoverArtwork?, modifier: Modifier = Modifier) {
  val cover = artwork?.bitmap
  val colors = MaterialTheme.colorScheme
  val shell = RoundedCornerShape(5.dp)
  Box(modifier.clip(shell).background(colors.secondaryContainer).border(1.dp, colors.outlineVariant, shell)
    .padding(start = 7.dp, top = 3.dp, end = 3.dp, bottom = 3.dp)) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)).background(colors.surfaceVariant),
      contentAlignment = Alignment.Center) {
      if (cover != null) Image(cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
      else if (icon != null) Image(icon, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
      else Text(game.title, style = MaterialTheme.typography.titleMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(10.dp), color = colors.onSurfaceVariant)
    }
  }
}
