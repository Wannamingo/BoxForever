package com.rfandango.haku_x

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.rfandango.haku_x.data.FastForwardSound
import com.rfandango.haku_x.data.MenuAudioStore

/** Mixes only emulator PCM and the selected local track. Voice has its own audio path. */
internal class FastForwardAudio(
  private val library: MenuAudioStore,
  private val setGameGain: (Float) -> Unit,
) {
  private var sound = FastForwardSound.GAME
  private var track: String? = null
  private var player: MediaPlayer? = null
  private var prepared = false
  private var musicGain = 0f
  private var fade: ValueAnimator? = null

  fun sync(mode: FastForwardSound, name: String?) {
    val selected = name.takeIf { mode == FastForwardSound.MUSIC }
    if (sound == mode && track == selected) return
    sound = mode
    track = selected
    when (mode) {
      FastForwardSound.GAME -> {
        setGameGain(1f)
        if (prepared) fadeTo(0f) else releaseTrack()
      }
      FastForwardSound.SILENCE -> {
        releaseTrack()
        setGameGain(0f)
      }
      FastForwardSound.MUSIC -> {
        releaseTrack()
        setGameGain(0f)
        library.fileForTrack(selected)?.let { play(it.path) }
      }
    }
  }

  private fun play(path: String) {
    val media = MediaPlayer()
    player = media
    try {
      media.setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build())
      media.setDataSource(path)
      media.setOnPreparedListener {
        if (player === it) {
          prepared = true
          it.isLooping = true
          it.setVolume(0f, 0f)
          it.start()
          fadeTo(1f)
        }
      }
      media.setOnErrorListener { failed, _, _ ->
        if (player === failed) releaseTrack()
        true
      }
      media.prepareAsync()
    } catch (_: Exception) {
      android.util.Log.w("FastForwardAudio", "Could not load the acceleration track")
      releaseTrack()
    }
  }

  private fun fadeTo(target: Float) {
    cancelFade()
    val animation = ValueAnimator.ofFloat(musicGain, target).apply {
      duration = 180L
      addUpdateListener {
        musicGain = it.animatedValue as Float
        player?.setVolume(musicGain, musicGain)
      }
      addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
          fade = null
          if (target == 0f) releaseTrack()
        }
      })
    }
    fade = animation
    animation.start()
  }

  private fun cancelFade() {
    fade?.removeAllListeners()
    fade?.removeAllUpdateListeners()
    fade?.cancel()
    fade = null
  }

  private fun releaseTrack() {
    cancelFade()
    player?.release()
    player = null
    prepared = false
    musicGain = 0f
  }

  fun stop() {
    sync(FastForwardSound.GAME, null)
    releaseTrack()
  }
}
