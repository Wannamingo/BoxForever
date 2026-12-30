package com.rfandango.haku_x

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import android.widget.Toast
import androidx.annotation.Keep
import com.rfandango.haku_x.data.GameSettingsProvider
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** The UI owns the switch. One worker owns both codecs and the replay clock. */
@Keep
internal class GameVideoReplay(context: Context, private val gameKey: String, private val gameSurface: () -> SurfaceView?) {
  private val app = context.applicationContext
  private val main = Handler(Looper.getMainLooper())
  private val thread = HandlerThread("BoxForever video replay").apply { start() }
  private val work = Handler(thread.looper)
  @Volatile var enabled = false
    private set
  @Volatile private var ticket = 0
  @Volatile private var playing = false
  private var session: Session? = null
  private var shuttingDown = false
  private var pendingCopies = 0
  private var saving = false

  private external fun nativeWindowTimestamp(): Long
  private external fun nativeAudioEnabled(enabled: Boolean)
  private external fun nativeReadAudio(buffer: ByteBuffer): Long

  fun toggle(isPlaying: Boolean) {
    if (Build.VERSION.SDK_INT < 29) {
      message(R.string.replay_requires_android10)
      return
    }
    playing = isPlaying
    enabled = !enabled
    val start = enabled
    val request = ++ticket
    work.post {
      if (request != ticket || shuttingDown) return@post
      dispose()
      if (!start) {
        message(R.string.replay_disabled)
        return@post
      }
      val next = Session(request, GameSettingsProvider.replayDuration(app))
      session = next
      protect(next) {
        next.open()
        changePlaying(next, playing)
        message(R.string.replay_enabled)
      }
    }
  }

  fun setPlaying(value: Boolean) {
    if (playing == value) return
    playing = value
    if (enabled) work.post { session?.let { protect(it) { changePlaying(it, value) } } }
  }

  fun save() {
    if (!enabled) {
      message(R.string.replay_turn_on_first)
      return
    }
    work.post {
      if (saving) {
        message(R.string.replay_saving)
        return@post
      }
      val current = session ?: return@post message(R.string.replay_no_clip)
      protect(current) {
        drain(current)
        val video = current.videoFormat ?: return@protect message(R.string.replay_no_clip)
        val audio = current.audioFormat ?: return@protect message(R.string.replay_no_clip)
        val clip = current.buffer.clip() ?: return@protect message(R.string.replay_no_clip)
        saving = true
        message(R.string.replay_saving)
        Thread({
          val success = runCatching { clip.use { export(it, video, audio) } }.onFailure {
            Log.w(TAG, "Could not save replay", it)
          }.isSuccess
          message(if (success) R.string.replay_saved else R.string.replay_failed)
          work.post { saving = false }
        }, "BoxForever replay export").start()
      }
    }
  }

  fun close() {
    enabled = false
    ticket++
    work.post {
      shuttingDown = true
      dispose()
      quitIfIdle()
    }
  }

  private fun quitIfIdle() {
    if (shuttingDown && pendingCopies == 0) thread.quitSafely()
  }

  private inner class Session(val request: Int, seconds: Int) {
    val cache = File(app.cacheDir, "replay-buffer")
    val buffer = ReplayBuffer(cache, seconds)
    val graphics = ReplayEncoderSurface(WIDTH, HEIGHT)
    var video: MediaCodec? = null
    var audio: MediaCodec? = null
    var target: Surface? = null
    var videoFormat: MediaFormat? = null
    var audioFormat: MediaFormat? = null
    var audioInput = -1
    var audioTimeUs = -1L
    val bufferInfo = MediaCodec.BufferInfo()
    var activeSince = 0L
    var elapsed = 0L
    var nextVideo = 0L
    val texture = ReplayTexture()
    var captureStamp = 0L
    var uploads = 0L
    var reused = 0L
    var copyInFlight = false
    @Volatile var closed = false
    var bitmap: Bitmap? = null // accessed on the main thread

    fun open() {
      prepareReplayCache(cache)
      val encoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
        info.isEncoder && info.isHardwareAccelerated && runCatching {
          val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
          MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
            caps.videoCapabilities?.areSizeAndRateSupported(WIDTH, HEIGHT, 30.0) == true
        }.getOrDefault(false)
      } ?: error("No hardware AVC encoder for 720p30")
      val avc = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
        setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
      }
      val videoCodec = MediaCodec.createByCodecName(encoder.name)
      video = videoCodec
      videoCodec.configure(avc, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      target = videoCodec.createInputSurface()
      videoCodec.start()
      graphics.open(checkNotNull(target))
      val aac = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 2).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
      }
      val audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
      audio = audioCodec
      audioCodec.configure(aac, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      audioCodec.start()
    }
  }

  private fun changePlaying(current: Session, active: Boolean) {
    if (active == (current.activeSince != 0L)) return
    val now = System.nanoTime()
    if (active) {
      current.activeSince = now
      current.nextVideo = now
      current.texture.reset()
      nativeAudioEnabled(true)
      work.post(pump)
    } else {
      feedAudio(current)
      nativeAudioEnabled(false)
      current.elapsed += now - current.activeSince
      current.activeSince = 0
      work.removeCallbacks(pump)
      drain(current)
    }
  }

  private val pump = object : Runnable {
    override fun run() {
      val current = session ?: return
      protect(current) {
        drain(current)
        val now = System.nanoTime()
        if (current.activeSince != 0L) {
          feedAudio(current)
          if (!current.copyInFlight && now >= current.nextVideo) {
            current.nextVideo = maxOf(current.nextVideo + FRAME_NS, now + FRAME_NS / 3)
            val stamp = nativeWindowTimestamp()
            val timeUs = (current.elapsed + now - current.activeSince) / 1_000
            if (current.texture.canReuse(stamp, timeUs)) {
              current.graphics.drawTexture(timeUs)
              current.reused++
            } else {
              current.captureStamp = stamp
              capture(current, current.activeSince, current.elapsed)
            }
          }
        }
        if (current.activeSince != 0L) work.postDelayed(this, 8)
      }
    }
  }

  private fun feedAudio(current: Session) {
    val encoder = checkNotNull(current.audio)
    repeat(8) {
      if (current.audioInput < 0) current.audioInput = encoder.dequeueInputBuffer(0)
      if (current.audioInput < 0) return
      val buffer = checkNotNull(encoder.getInputBuffer(current.audioInput))
      val timestamp = nativeReadAudio(buffer)
      if (timestamp < 0) return
      val time = maxOf((current.elapsed + timestamp - current.activeSince) / 1_000, current.audioTimeUs + 1)
      encoder.queueInputBuffer(current.audioInput, 0, 1024, time, 0)
      current.audioInput = -1
      current.audioTimeUs = time
    }
  }

  private fun capture(current: Session, since: Long, elapsed: Long) {
    current.copyInFlight = true
    pendingCopies++
    main.post {
      val view = gameSurface()
      if (current.closed || view == null || view.width <= 0 || view.height <= 0 || !view.holder.surface.isValid) {
        work.post { copied(current, since, 0L, null) }
        return@post
      }
      val scale = minOf(1.0, WIDTH.toDouble() / view.width, HEIGHT.toDouble() / view.height)
      val w = (view.width * scale).roundToInt().coerceAtLeast(1)
      val h = (view.height * scale).roundToInt().coerceAtLeast(1)
      try {
        val bitmap = current.bitmap?.takeIf { it.width == w && it.height == h } ?: run {
          current.bitmap?.recycle()
          Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { current.bitmap = it }
        }
        val time = (elapsed + System.nanoTime() - since) / 1_000
        PixelCopy.request(view, bitmap,
          { result -> copied(current, since, time, bitmap.takeIf { result == PixelCopy.SUCCESS }) }, work)
      } catch (e: RuntimeException) {
        work.post { copied(current, since, 0L, null) }
      }
    }
  }

  private fun copied(current: Session, since: Long, time: Long, bitmap: Bitmap?) {
    current.copyInFlight = false
    pendingCopies--
    if (current.closed) releaseBitmap(current)
    else if (bitmap != null && current.activeSince == since) protect(current) {
      drain(current)
      current.graphics.draw(bitmap, time)
      current.uploads++
      current.texture.markUploaded(current.captureStamp, time)
    }
    quitIfIdle()
  }

  private fun drain(current: Session) {
    drainTrack(current, checkNotNull(current.video), true)
    drainTrack(current, checkNotNull(current.audio), false)
  }

  private fun drainTrack(current: Session, codec: MediaCodec, video: Boolean) {
    val info = current.bufferInfo
    repeat(32) {
      val index = codec.dequeueOutputBuffer(info, 0)
      if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
        if (video) current.videoFormat = codec.outputFormat else current.audioFormat = codec.outputFormat
      } else if (index >= 0) {
        try {
          if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val buffer = checkNotNull(codec.getOutputBuffer(index))
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            current.buffer.add(info.presentationTimeUs, buffer, video,
              video && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
          }
        } finally {
          codec.releaseOutputBuffer(index, false)
        }
      } else return
    }
  }

  private fun protect(current: Session, work: () -> Unit) {
    try {
      work()
    } catch (e: Exception) {
      Log.w(TAG, "Replay encoder stopped", e)
      if (session === current) dispose()
      main.post {
        if (ticket == current.request) {
          enabled = false
          message(R.string.replay_encoder_failed)
        }
      }
    }
  }

  private fun releaseBitmap(current: Session) {
    main.post {
      current.bitmap?.recycle()
      current.bitmap = null
    }
  }

  private fun dispose() {
    val current = session ?: return
    session = null
    current.closed = true
    work.removeCallbacks(pump)
    if (current.activeSince != 0L) nativeAudioEnabled(false)
    runCatching { current.buffer.close() }.onFailure { Log.w(TAG, "Could not close replay cache", it) }
    Log.i(TAG, "Replay uploads=" + current.uploads + " texture repeats=" + current.reused)
    current.graphics.close()
    for (codec in listOfNotNull(current.audio, current.video)) {
      runCatching { codec.stop() }
      runCatching { codec.release() }
    }
    current.target?.release()
    if (!current.copyInFlight) releaseBitmap(current)
  }

  private fun export(clip: ReplayBuffer.Clip, video: MediaFormat, audio: MediaFormat) {
    val tmp = File.createTempFile("replay-", ".mp4", app.cacheDir)
    try {
      val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      try {
        val videoTrack = muxer.addTrack(video)
        val audioTrack = muxer.addTrack(audio)
        muxer.start()
        val start = clip.video.first().timeUs
        val info = MediaCodec.BufferInfo()
        val samples = (clip.video.map { videoTrack to it } + clip.audio.map { audioTrack to it })
          .sortedBy { it.second.timeUs }
        val data = ByteBuffer.allocate(samples.maxOf { it.second.size })
        for ((track, packet) in samples) {
          clip.read(packet, data)
          info.set(0, packet.size, packet.timeUs - start, if (packet.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
          muxer.writeSampleData(track, data, info)
        }
        muxer.stop()
      } finally {
        muxer.release()
      }
      val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "BoxForever-" + System.currentTimeMillis() + ".mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/BoxForever")
        put(MediaStore.Video.Media.IS_PENDING, 1)
      }
      val resolver = app.contentResolver
      val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
      try {
        checkNotNull(resolver.openOutputStream(uri)).use { output -> tmp.inputStream().use { it.copyTo(output) } }
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) == 1)
      } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
      }
      runCatching {
        com.rfandango.haku_x.data.GameMediaStore(app).use { it.add(gameKey, uri, "video/mp4") }
      }.onFailure { android.util.Log.w(TAG, "Could not index replay", it) }
    } finally {
      tmp.delete()
    }
  }

  private fun message(id: Int) {
    main.post { Toast.makeText(app, id, Toast.LENGTH_SHORT).show() }
  }

  companion object {
    private const val TAG = "BoxForever-replay"
    private const val WIDTH = 1280
    private const val HEIGHT = 720
    private const val FRAME_NS = 1_000_000_000L / 30
    private var cachePrepared = false

    @Synchronized private fun prepareReplayCache(directory: File) {
      check(directory.isDirectory || directory.mkdirs()) { "Could not create replay cache" }
      if (cachePrepared) return
      // The native process ended without closing a previous recording.
      directory.listFiles()?.filter { it.name.startsWith("packets-") && it.extension == "bin" }
        ?.forEach { it.delete() }
      cachePrepared = true
    }
  }
}
