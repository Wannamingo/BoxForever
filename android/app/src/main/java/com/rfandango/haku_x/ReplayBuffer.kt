package com.rfandango.haku_x

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger

/** Packet metadata stays in memory. Encoded data lives in bounded, append-only cache files. */
internal class ReplayBuffer(
  private val directory: File,
  private val seconds: Int = DEFAULT_SECONDS,
  private val maxBytes: Int = (seconds + 12) * 1024 * 1024,
  private val segmentBytes: Int = 4 * 1024 * 1024,
) : Closeable {
  private val windowUs = seconds * 1_000_000L

  class Segment(val file: File) {
    private val references = AtomicInteger(1) // the open writer

    fun retain() { references.incrementAndGet() }
    fun release() {
      if (references.decrementAndGet() == 0) file.delete()
    }
  }

  data class Packet(val timeUs: Long, val size: Int, val key: Boolean, val segment: Segment, val offset: Long)

  class Clip(val video: List<Packet>, val audio: List<Packet>) : Closeable {
    // Export can overlap pruning or closing the recording session.
    private val segments = (video.asSequence() + audio.asSequence()).map { it.segment }.distinct().toList()
    private var source: Segment? = null
    private var reader: FileChannel? = null

    init { segments.forEach(Segment::retain) }

    fun read(packet: Packet, destination: ByteBuffer) {
      if (packet.segment !== source) {
        reader?.close()
        reader = RandomAccessFile(packet.segment.file, "r").channel
        source = packet.segment
      }
      val input = checkNotNull(reader)
      input.position(packet.offset)
      destination.clear()
      destination.limit(packet.size)
      while (destination.hasRemaining()) check(input.read(destination) > 0) { "Incomplete replay packet" }
      destination.flip()
    }

    override fun close() {
      try {
        reader?.close()
      } finally {
        segments.forEach(Segment::release)
      }
    }
  }

  private val video = ArrayDeque<Packet>()
  private val audio = ArrayDeque<Packet>()
  private var totalBytes = 0L
  private var segment: Segment? = null
  private var writer: FileChannel? = null

  fun add(timeUs: Long, data: ByteBuffer, isVideo: Boolean, key: Boolean = false) {
    val track = if (isVideo) video else audio
    if (track.lastOrNull()?.let { timeUs <= it.timeUs } == true) return
    if (isVideo && video.isEmpty() && !key) return
    val size = data.remaining()
    if (size == 0 || size > maxBytes) return
    if (writer?.let { it.position() + size <= segmentBytes } != true) {
      closeWriter()
      val next = Segment(File.createTempFile("packets-", ".bin", directory))
      segment = next
      writer = RandomAccessFile(next.file, "rw").channel
    }
    val output = checkNotNull(writer)
    val offset = output.position()
    while (data.hasRemaining()) check(output.write(data) > 0) { "Could not write replay packet" }
    val owner = checkNotNull(segment)
    owner.retain()
    track.addLast(Packet(timeUs, size, key, owner, offset))
    totalBytes += size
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
    val packet = track.removeFirst()
    totalBytes -= packet.size
    packet.segment.release()
  }

  fun clip(): Clip? {
    val end = minOf(video.lastOrNull()?.timeUs ?: return null, audio.lastOrNull()?.timeUs ?: return null)
    val from = video.lastOrNull { it.key && it.timeUs <= end - windowUs } ?: video.first()
    if (end - from.timeUs < 350_000) return null
    val frames = video.filter { it.timeUs in from.timeUs..end }
    val sound = audio.filter { it.timeUs in from.timeUs..end }
    return if (frames.size >= 2 && sound.isNotEmpty()) Clip(frames, sound) else null
  }

  private fun closeWriter() {
    try {
      writer?.close()
    } finally {
      segment?.release()
      segment = null
      writer = null
    }
  }

  override fun close() {
    try {
      closeWriter()
    } finally {
      while (video.isNotEmpty()) drop(video)
      while (audio.isNotEmpty()) drop(audio)
    }
  }

  companion object {
    const val DEFAULT_SECONDS = 20
    val DURATIONS = listOf(DEFAULT_SECONDS, 30, 45, 60, 90, 120, 150, 180)
  }
}
