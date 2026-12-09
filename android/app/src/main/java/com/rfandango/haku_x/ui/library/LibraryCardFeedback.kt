package com.rfandango.haku_x.ui.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import com.rfandango.haku_x.data.Game

internal class LibraryCardFeedback {
  var selected by mutableStateOf<Game?>(null)
  private val pulse = Animatable(0f)

  suspend fun confirm() {
    pulse.snapTo(-1f)
    pulse.animateTo(1f, tween(115))
  }

  fun scale(game: Game): Float = if (selected?.uri == game.uri) 1f + .035f * pulse.value else 1f
  fun opacity(game: Game): Float = if (selected?.uri?.let { it != game.uri } == true) .83f else 1f
}

@Composable
internal fun Modifier.libraryCardFeedback(
  game: Game, feedback: LibraryCardFeedback, focused: Boolean, focusScale: Float = 1.055f,
): Modifier {
  val scale = animateFloatAsState(if (focused) focusScale else 1f, tween(135), label = "Library focus")
  val opacity = animateFloatAsState(feedback.opacity(game), tween(100), label = "Library activation")
  return zIndex(if (focused || feedback.selected?.uri == game.uri) 1f else 0f).graphicsLayer {
    scaleX = scale.value * feedback.scale(game)
    scaleY = scaleX
    alpha = opacity.value
  }
}
