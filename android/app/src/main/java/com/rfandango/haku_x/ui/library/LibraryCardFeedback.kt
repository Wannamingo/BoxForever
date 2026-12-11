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
  enabled: Boolean, focused: Boolean, focusScale: Float = 1.055f,
): Modifier {
  if (!enabled) return this
  val scale = animateFloatAsState(if (focused) focusScale else 1f, tween(135), label = "Library focus")
  return zIndex(if (focused) 1f else 0f).graphicsLayer {
    scaleX = scale.value
    scaleY = scaleX
  }
}
