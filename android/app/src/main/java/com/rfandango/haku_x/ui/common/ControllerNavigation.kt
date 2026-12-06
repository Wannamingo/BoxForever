package com.rfandango.haku_x.ui.common

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/** One action per press, even when Android repeats a held key. */
internal fun Modifier.onShoulderPress(move: (Int) -> Unit): Modifier = onPreviewKeyEvent { event ->
  val step = when (event.key) {
    Key.ButtonL1 -> -1
    Key.ButtonR1 -> 1
    else -> return@onPreviewKeyEvent false
  }
  if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) move(step)
  true
}
