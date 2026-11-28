package com.rfandango.haku_x

/** Encoded packets only. Video always starts at a sync frame. */
internal class ReplayBuffer(
  private val windowUs: Long = 20_000_000,
  private val maxBytes: Int = 24 * 1024 * 1024,
) {
  data class Packet(val timeUs: Long, val bytes: ByteArray, val key: Boolean = false)
  data class Clip(val video: List<Packet>, val audio: List<Packet>)

  private val video = ArrayDeque<Packet>()
  private val audio = ArrayDeque<Packet>()
  private var totalBytes = 0L

  fun add(packet: Packet, isVideo: Boolean) {
    val track = if (isVideo) video else audio
    if (track.lastOrNull()?.let { packet.timeUs <= it.timeUs } == true) return
    if (isVideo && video.isEmpty() && !packet.key) return
    track.addLast(packet)
    totalBytes += packet.bytes.size
    val start = video.lastOrNull()?.timeUs?.minus(windowUs)
    val sync = start?.let { time -> video.lastOrNull { it.key && it.timeUs <= time } }
    if (sync != null) {
      while (video.first().timeUs < sync.timeUs) drop(video)
    }
    discardOldAudio()
    while (totalBytes > maxBytes && video.isNotEmpty()) {
      drop(video)
      while (video.isNotEmpty() && !video.first().key) drop(video)
      discardOldAudio()
    }
    while (totalBytes > maxBytes && audio.isNotEmpty()) drop(audio)
  }

  private fun discardOldAudio() {
    val first = video.firstOrNull()?.timeUs
      ?: audio.lastOrNull()?.timeUs?.minus(windowUs)
      ?: return
    while (audio.firstOrNull()?.let { it.timeUs < first } == true) drop(audio)
  }

  private fun drop(track: ArrayDeque<Packet>) {
    totalBytes -= track.removeFirst().bytes.size
  }

  fun clip(): Clip? {
    val end = minOf(video.lastOrNull()?.timeUs ?: return null, audio.lastOrNull()?.timeUs ?: return null)
    val from = video.lastOrNull { it.key && it.timeUs <= end - windowUs } ?: video.first()
    if (end - from.timeUs < 350_000) return null
    val frames = video.filter { it.timeUs in from.timeUs..end }
    val sound = audio.filter { it.timeUs in from.timeUs..end }
    return if (frames.size >= 2 && sound.isNotEmpty()) Clip(frames, sound) else null
  }
}
