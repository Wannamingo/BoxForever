package com.rfandango.haku_x.data

import com.rfandango.haku_x.R

internal enum class FastForwardSound(val id: String, val label: Int) {
  GAME("game", R.string.fast_forward_sound_game),
  SILENCE("silence", R.string.fast_forward_sound_silence),
  MUSIC("music", R.string.fast_forward_sound_music),
}

internal const val BUILT_IN_VHS_TRACK = "builtin:vhs"

internal data class FastForwardEffects(
  val sound: FastForwardSound = FastForwardSound.GAME,
  val track: String? = null,
  val vhs: Boolean = false,
)
