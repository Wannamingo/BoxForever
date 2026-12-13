package com.rfandango.haku_x.ui.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex

@Composable
internal fun Modifier.libraryCardFeedback(
  enabled: Boolean, focused: Boolean, focusScale: Float = 1.055f, pressed: Boolean? = null,
): Modifier {
  if (!enabled && pressed == null) return this
  val highlighted = enabled && focused
  val scale = animateFloatAsState(
    (if (highlighted) focusScale else 1f) * (if (pressed == true) .98f else 1f),
    tween(if (pressed == true) 80 else 112),
    label = "Library card feedback",
  )
  return zIndex(if (highlighted) 1f else 0f).graphicsLayer {
    scaleX = scale.value
    scaleY = scaleX
  }
}
