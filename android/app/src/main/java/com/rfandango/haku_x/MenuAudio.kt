package com.rfandango.haku_x

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.SystemClock
import androidx.compose.runtime.staticCompositionLocalOf
import com.rfandango.haku_x.data.MenuAudioStore

internal val LocalMenuTick = staticCompositionLocalOf<() -> Unit> { {} }

internal class MenuAudio(private val context: Context) {
  private val store = MenuAudioStore(context)
  private val manager = context.getSystemService(AudioManager::class.java)
  private val musicAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
  private var foreground = false
  private var focused = false
  private var requestedFocus = false
  private var player: MediaPlayer? = null
  private var prepared = false
  private var pool: SoundPool? = null
  private var sound = 0
  private var lastTick = 0L
  private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    when (key) {
      "music", "track" -> refreshMusic()
      "sounds" -> refreshSound(preview = true)
    }
  }
  private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
    .setAudioAttributes(musicAttributes)
    .setAcceptsDelayedFocusGain(true)
    .setWillPauseWhenDucked(true)
    .setOnAudioFocusChangeListener { change ->
      focused = change == AudioManager.AUDIOFOCUS_GAIN
      if (change == AudioManager.AUDIOFOCUS_LOSS) requestedFocus = false
      updatePlayback()
    }.build()

  fun start() {
    if (foreground) return
    foreground = true
    store.preferences.registerOnSharedPreferenceChangeListener(listener)
    refreshMusic()
    refreshSound()
  }

  fun stop() {
    foreground = false
    store.preferences.unregisterOnSharedPreferenceChangeListener(listener)
    refreshMusic()
    refreshSound()
  }

  fun tick() {
    val now = SystemClock.uptimeMillis()
    if (!foreground || sound == 0 || now - lastTick < 85) return
    pool?.play(sound, 0.75f, 0.75f, 1, 0, 1f)
    lastTick = now
  }

  private fun refreshSound(preview: Boolean = false) {
    if (!foreground || !store.soundsEnabled) {
      pool?.release()
      pool = null
      sound = 0
      return
    }
    if (pool != null) return
    val samplePool = SoundPool.Builder().setMaxStreams(1)
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
      .build()
    pool = samplePool
    samplePool.setOnLoadCompleteListener { source, id, status ->
      if (pool === source && status == 0) {
        sound = id
        if (preview) tick()
      }
    }
    samplePool.load(context, R.raw.menu_tick, 1)
  }

  private fun refreshMusic() {
    releasePlayer()
    if (!foreground || !store.musicEnabled) {
      if (requestedFocus) manager.abandonAudioFocusRequest(focus)
      requestedFocus = false
      focused = false
      return
    }
    if (!requestedFocus) {
      val result = manager.requestAudioFocus(focus)
      focused = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
      requestedFocus = result != AudioManager.AUDIOFOCUS_REQUEST_FAILED
    }
    prepareTrack(allowCustom = true)
  }

  private fun prepareTrack(allowCustom: Boolean) {
    val file = store.selectedFile().takeIf { allowCustom }
    val next = MediaPlayer()
    player = next
    next.setOnPreparedListener {
      if (player === it) {
        prepared = true
        updatePlayback()
      }
    }
    next.setOnErrorListener { failed, _, _ ->
      if (player === failed) trackFailed(file != null)
      true
    }
    runCatching {
      next.setAudioAttributes(musicAttributes)
      if (file != null) next.setDataSource(file.absolutePath)
      else requireNotNull(context.resources.openRawResourceFd(R.raw.menu_music)).use { next.setDataSource(it) }
      next.isLooping = true
      next.setVolume(0.35f, 0.35f)
      next.prepareAsync()
    }.onFailure { trackFailed(file != null) }
  }

  private fun trackFailed(custom: Boolean) {
    releasePlayer()
    if (custom && foreground && store.musicEnabled) prepareTrack(allowCustom = false)
  }

  private fun updatePlayback() {
    if (!prepared) return
    player?.let {
      if (foreground && focused) it.start()
      else if (it.isPlaying) it.pause()
    }
  }

  private fun releasePlayer() {
    val previous = player
    player = null
    prepared = false
    previous?.release()
  }
}
