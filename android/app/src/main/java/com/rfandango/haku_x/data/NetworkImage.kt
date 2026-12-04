package com.rfandango.haku_x.data

import java.io.Closeable
import java.io.IOException

internal data class NetworkImageVersion(val size: Long, val identity: String)

internal interface NetworkImageStream : Closeable {
  val version: NetworkImageVersion
  fun read(offset: Long, target: ByteArray)
}

internal class NetworkImageChanged : IOException()
internal class NetworkImageProtocolError : IOException()

/** Per descriptor RAM cache. Any transport error drops the old connection and its cached blocks. */
internal class NetworkImage(
  private val connect: () -> NetworkImageStream,
  private val blockSize: Int = 256 * 1024,
  cacheBytes: Int = 16 * 1024 * 1024,
) : Closeable {
  private val maxBlocks = (cacheBytes / blockSize).coerceAtLeast(1)
  private var stream: NetworkImageStream? = connect()
  val version = stream!!.version
  val length: Long get() = version.size
  private val blocks = LinkedHashMap<Long, ByteArray>(16, .75f, true)
  private var usedCacheBytes = 0L
  private var failed: IOException? = null
  private var closed = false
  var fetchedBytes = 0L
    private set
  var peakCacheBytes = 0L
    private set
  var reconnects = 0
    private set
  private val latencies = LongArray(1024)
  private var misses = 0L
  private var slowMisses = 0L
  private var cacheHits = 0L

  fun read(offset: Long, size: Int, buffer: ByteArray): Int {
    if (closed) throw IOException("Network disc is closed")
    failed?.let { throw it }
    if (offset < 0 || size !in 0..buffer.size) throw IOException("Invalid network disc read")
    val count = minOf(size.toLong(), (length - offset).coerceAtLeast(0)).toInt()
    var written = 0
    while (written < count) {
      val position = offset + written
      val start = position / blockSize * blockSize
      val cached = blocks[start]
      if (cached != null) cacheHits++
      val block = cached ?: timedFetch(start).also {
        if (blocks.size == maxBlocks) usedCacheBytes -= blocks.remove(blocks.keys.first())!!.size
        blocks[start] = it
        usedCacheBytes += it.size
        peakCacheBytes = maxOf(peakCacheBytes, usedCacheBytes)
      }
      val from = (position - start).toInt()
      val copied = minOf(count - written, block.size - from)
      block.copyInto(buffer, written, from, from + copied)
      written += copied
    }
    return written
  }

  private fun timedFetch(offset: Long): ByteArray {
    val start = System.nanoTime()
    return try { fetch(offset) } finally {
      val elapsed = (System.nanoTime() - start) / 1_000_000L
      latencies[(misses % latencies.size).toInt()] = elapsed
      misses++
      if (elapsed > 100) slowMisses++
    }
  }

  fun latencySummary(): String {
    val sorted = latencies.copyOf(minOf(misses, latencies.size.toLong()).toInt()).sortedArray()
    fun percentile(percent: Int) = sorted.getOrElse((sorted.size * percent + 99) / 100 - 1) { 0 }
    return "hits=$cacheHits misses=$misses miss_p95_ms=${percentile(95)} miss_p99_ms=${percentile(99)} over100ms=$slowMisses"
  }

  private fun fetch(offset: Long): ByteArray {
    val bytes = ByteArray(minOf(blockSize.toLong(), length - offset).toInt())
    for (attempt in 0..1) {
      try {
        val source = stream ?: connect().also { opened ->
          stream = opened
          if (opened.version != version) throw NetworkImageChanged()
          reconnects++
        }
        source.read(offset, bytes)
        fetchedBytes += bytes.size
        return bytes
      } catch (error: IOException) {
        disconnect()
        if (attempt == 1 || error is NetworkImageChanged || error is NetworkImageProtocolError) {
          failed = error
          throw error
        }
        try {
          Thread.sleep(250)
        } catch (_: InterruptedException) {
          Thread.currentThread().interrupt()
          failed = error
          throw error
        }
      }
    }
    error("Unreachable")
  }

  private fun disconnect() {
    blocks.clear()
    usedCacheBytes = 0L
    stream?.let { runCatching { it.close() } }
    stream = null
  }

  override fun close() {
    closed = true
    disconnect()
  }
}
