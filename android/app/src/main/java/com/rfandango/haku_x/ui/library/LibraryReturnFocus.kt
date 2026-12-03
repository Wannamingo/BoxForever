package com.rfandango.haku_x.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager

@Composable
internal fun rememberLibraryReturnFocus(restore: Boolean): FocusRequester {
  val requester = remember { FocusRequester() }
  val input = LocalInputModeManager.current
  LaunchedEffect(restore) {
    if (restore && input.inputMode == InputMode.Keyboard) {
      withFrameNanos { }
      requester.requestFocus()
    }
  }
  return requester
}
