package com.rfandango.haku_x.data

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

internal data class NetworkImageVersion(val size: Long, val identity: String)

internal interface NetworkImageStream : Closeable {
  val version: NetworkImageVersion
  fun read(offset: Long, target: ByteArray)
}

/** A range that can run independently from the gameplay reader and be interrupted on a seek. */
internal interface NetworkImageRange {
  /** Reports the exclusive end of each complete block in the requested range. */
  fun read(blockSize: Int, onBlock: (Int) -> Unit)
  fun cancel()
}

internal interface ReadAheadImageStream : NetworkImageStream {
  fun range(offset: Long, target: ByteArray): NetworkImageRange
}

internal class NetworkImageChanged : IOException()
internal class NetworkImageProtocolError : IOException()

/** Per descriptor RAM cache. Any transport error drops the old connection and its cached blocks. */
internal class NetworkImage(
  private val connect: () -> NetworkImageStream,
  private val blockSize: Int = 256 * 1024,
  cacheBytes: Int = 16 * 1024 * 1024,
  readAheadBlocks: Int = 0,
) : Closeable {
  private class Prefetch(
    val offset: Long,
    val bytes: ByteArray,
    val range: NetworkImageRange,
    val ready: List<CompletableFuture<Unit>>,
    val task: FutureTask<Unit>,
    val startsWithDemand: Boolean,
    var collected: Int = 0,
  )

  private val maxBlocks = (cacheBytes / blockSize).coerceAtLeast(1)
  private val batchBlocks = readAheadBlocks.coerceIn(0, maxBlocks)
  private val worker = if (batchBlocks > 1) Executors.newSingleThreadExecutor { task ->
    Thread(task, "boxforever-xiso-ahead").apply { isDaemon = true }
  } else null
  private var stream: NetworkImageStream? = connect()
  val version = stream!!.version
  val length: Long get() = version.size
  private val blocks = LinkedHashMap<Long, ByteArray>(16, .75f, true)
  private var usedCacheBytes = 0L
  private var failed: IOException? = null
  private var closed = false
  // Only the descriptor's reader changes cache or session state. The worker only fills its own buffer.
  private var prefetch: Prefetch? = null
  private var lastDemandBlock = -1L
  private var forward = false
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
  private var rangeRequests = 0L
  private var prefetchedBytes = 0L

  fun read(offset: Long, size: Int, buffer: ByteArray): Int {
    if (closed) throw IOException("Network disc is closed")
    failed?.let { throw it }
    if (offset < 0 || size !in 0..buffer.size) throw IOException("Invalid network disc read")
    val count = minOf(size.toLong(), (length - offset).coerceAtLeast(0)).toInt()
    var written = 0
    while (written < count) {
      val position = offset + written
      val start = position / blockSize * blockSize
      collectPrefetch()
      if (start != lastDemandBlock) {
        forward = lastDemandBlock >= 0 && start - lastDemandBlock == blockSize.toLong()
        lastDemandBlock = start
      }
      val cached = blocks[start]
      if (cached != null) cacheHits++
      val block = cached ?: timedFetch(start)
      if (forward) queuePrefetch(start)
      val from = (position - start).toInt()
      val copied = minOf(count - written, block.size - from)
      block.copyInto(buffer, written, from, from + copied)
      written += copied
    }
    return written
  }

  private fun timedFetch(offset: Long): ByteArray {
    val start = System.nanoTime()
    return try {
      val ahead = prefetch
      if (ahead != null && offset >= ahead.offset && offset - ahead.offset < ahead.bytes.size) {
        collectPrefetch(through = offset)
        blocks[offset]?.let { return it }
      } else {
        cancelPrefetch()
      }
      val count = if (worker != null && forward) rangeSize(offset, batchBlocks) else rangeSize(offset, 1)
      if (count > blockSize && startPrefetch(offset, count, startsWithDemand = true)) {
        collectPrefetch(through = offset)
        blocks[offset]?.let { return it }
      }
      cacheBlock(offset, fetch(offset, rangeSize(offset, 1)))
      blocks.getValue(offset)
    } finally {
      val elapsed = (System.nanoTime() - start) / 1_000_000L
      latencies[(misses % latencies.size).toInt()] = elapsed
      misses++
      if (elapsed > 100) slowMisses++
    }
  }

  fun latencySummary(): String {
    val sorted = latencies.copyOf(minOf(misses, latencies.size.toLong()).toInt()).sortedArray()
    fun percentile(percent: Int) = sorted.getOrElse((sorted.size * percent + 99) / 100 - 1) { 0 }
    return "hits=$cacheHits misses=$misses miss_p95_ms=${percentile(95)} miss_p99_ms=${percentile(99)} over100ms=$slowMisses" +
      if (worker == null) "" else " ranges=$rangeRequests ahead_bytes=$prefetchedBytes"
  }

  private fun rangeSize(offset: Long, limit: Int): Int {
    var count = 0
    while (count < limit * blockSize && count.toLong() < length - offset && !blocks.containsKey(offset + count)) {
      count += minOf(blockSize.toLong(), length - offset - count).toInt()
    }
    return count
  }

  private fun cacheBlock(offset: Long, bytes: ByteArray) {
    if (blocks.containsKey(offset)) return
    if (blocks.size == maxBlocks) usedCacheBytes -= blocks.remove(blocks.keys.first())!!.size
    blocks[offset] = bytes
    usedCacheBytes += bytes.size
    peakCacheBytes = maxOf(peakCacheBytes, usedCacheBytes)
  }

  private fun queuePrefetch(offset: Long) {
    if (worker == null || prefetch != null) return
    // Keep at most one batch in flight. A cached backward lookup can keep a useful pending range alive.
    var next = offset
    repeat(batchBlocks) {
      if (length - next <= blockSize) return
      next += blockSize
      val count = rangeSize(next, batchBlocks)
      if (count != 0) {
        startPrefetch(next, count)
        return
      }
    }
  }

  private fun startPrefetch(offset: Long, count: Int, startsWithDemand: Boolean = false): Boolean {
    val executor = worker ?: return false
    val source = stream as? ReadAheadImageStream ?: return false
    val bytes = ByteArray(count)
    val range = source.range(offset, bytes)
    val ready = List((count - 1) / blockSize + 1) { CompletableFuture<Unit>() }
    val task = FutureTask<Unit> {
      try {
        range.read(blockSize) { end -> ready[(end - 1) / blockSize].complete(Unit) }
      } catch (failure: Throwable) {
        ready.forEach { it.completeExceptionally(failure) }
        throw failure
      }
    }
    prefetch = Prefetch(offset, bytes, range, ready, task, startsWithDemand)
    rangeRequests++
    executor.execute(task)
    return true
  }

  private fun collectPrefetch(through: Long? = null) {
    val ahead = prefetch ?: return
    try {
      while (ahead.collected < ahead.ready.size) {
        val index = ahead.collected
        val start = index * blockSize
        val offset = ahead.offset + start
        val complete = ahead.ready[index]
        if (!complete.isDone && (through == null || offset > through)) return
        complete.get()
        val end = start + minOf(blockSize, ahead.bytes.size - start)
        cacheBlock(offset, ahead.bytes.copyOfRange(start, end))
        fetchedBytes += end - start
        if (!ahead.startsWithDemand || index != 0) prefetchedBytes += end - start
        ahead.collected++
      }
      prefetch = null
    } catch (error: ExecutionException) {
      prefetch = null
      val failure = error.cause ?: error
      if (failure is NetworkImageChanged || failure is NetworkImageProtocolError) {
        failed = failure
        disconnect()
        throw failure
      }
      if (failure !is IOException) throw failure
      // Speculation is optional. A transient failure goes through normal demand/retry if needed.
    } catch (_: InterruptedException) {
      cancelPrefetch()
      Thread.currentThread().interrupt()
      throw IOException("Interrupted while reading the network disc")
    }
  }

  private fun cancelPrefetch() {
    val ahead = prefetch ?: return
    prefetch = null
    ahead.range.cancel()
    ahead.task.cancel(false)
  }

  private fun fetch(offset: Long, count: Int): ByteArray {
    val bytes = ByteArray(count)
    for (attempt in 0..1) {
      try {
        val source = stream ?: connect().also { opened ->
          stream = opened
          if (opened.version != version) throw NetworkImageChanged()
          reconnects++
        }
        rangeRequests++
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
    cancelPrefetch()
    blocks.clear()
    usedCacheBytes = 0L
    stream?.let { runCatching { it.close() } }
    stream = null
  }

  override fun close() {
    closed = true
    disconnect()
    worker?.shutdownNow()
  }
}
