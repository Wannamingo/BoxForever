package com.rfandango.haku_x.data

import java.io.IOException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class NetworkImageTest {
  @Test fun crossBlockReadsEvictTheLeastRecentlyUsedBlock() {
    val data = ByteArray(22) { it.toByte() }
    val calls = mutableListOf<Long>()
    NetworkImage({ source(data, calls) }, blockSize = 4, cacheBytes = 8).use { image ->
      val out = ByteArray(6)
      assertEquals(6, image.read(3, out.size, out))
      assertArrayEquals(data.copyOfRange(3, 9), out)
      assertEquals(listOf(0L, 4L, 8L), calls)
      image.read(5, 1, out)
      image.read(0, 1, out)
      image.read(5, 1, out)
      assertEquals(listOf(0L, 4L, 8L, 0L), calls)
      assertEquals(2, image.read(20, out.size, out))
      assertEquals(0, image.read(22, out.size, out))
      assertEquals(8, image.peakCacheBytes)
      assertEquals(18, image.fetchedBytes)
    }
  }

  @Test fun shortDisconnectReconnectsWithTheSameVersionAndClearsCachedBlocks() {
    val data = ByteArray(12) { it.toByte() }
    var connects = 0
    val calls = mutableListOf<Long>()
    NetworkImage({
      val first = ++connects == 1
      source(data, calls, fail = { first && it == 4L })
    }, blockSize = 4, cacheBytes = 8).use { image ->
      val out = ByteArray(4)
      image.read(0, out.size, out)
      image.read(4, out.size, out)
      assertArrayEquals(data.copyOfRange(4, 8), out)
      image.read(0, out.size, out)
      assertEquals(2, connects)
      assertEquals(1, image.reconnects)
      assertEquals(listOf(0L, 4L, 4L, 0L), calls)
    }
  }

  @Test fun replacementOrLongOutageStopsTheSessionIncludingOldCacheHits() {
    for (replaced in listOf(false, true)) {
      val data = ByteArray(12)
      var attempts = 0
      NetworkImage({
        val first = ++attempts == 1
        if (!first && !replaced) throw IOException("offline")
        source(data, mutableListOf(), id = if (first) "original" else "new", fail = { it == 4L })
      }, blockSize = 4, cacheBytes = 8).use { image ->
        val out = ByteArray(4)
        image.read(0, out.size, out)
        val error = assertThrows(IOException::class.java) { image.read(4, out.size, out) }
        assertEquals(replaced, error is NetworkImageChanged)
        assertThrows(IOException::class.java) { image.read(0, out.size, out) }
        assertEquals(2, attempts)
      }
    }
  }

  @Test fun requestsOnlyTheRequestedBytesAndRejectsAnUnchangedLengthWithANewTag() {
    val bytes = ByteArray(4096) { (it % 239).toByte() }
    var etag = "\"v1\""
    val ranges = mutableListOf<String>()
    server { exchange ->
      val range = exchange.getHeader("Range")!!
      ranges += range
      val expected = exchange.getHeader("If-Range")
      if (expected != null && expected != etag) {
        MockResponse().setResponseCode(200)
      } else {
        val (first, last) = range.removePrefix("bytes=").split('-').map(String::toInt)
        MockResponse().setResponseCode(206)
          .addHeader("Content-Range", "bytes $first-$last/${bytes.size}")
          .addHeader("ETag", etag)
          .setBody(Buffer().write(bytes, first, last - first + 1))
      }
    }.use { server ->
      HttpRangeImage(URI(server.url("/game.xiso").toString())).use { image ->
        val out = ByteArray(18)
        image.read(2048, out)
        assertArrayEquals(bytes.copyOfRange(2048, 2066), out)
        etag = "\"v2\""
        assertThrows(NetworkImageChanged::class.java) { image.read(2500, out) }
        assertEquals(listOf("bytes=0-0", "bytes=2048-2065", "bytes=2500-2517"), ranges)
      }
    }
  }

  @Test fun rejectsFullResponsesAndWrongPartialBounds() {
    for (status in listOf(200, 206)) {
      server {
        MockResponse().setResponseCode(status)
          .addHeader("Content-Range", "bytes 1-1/64")
          .addHeader("ETag", "\"v1\"")
          .setBody("0")
      }.use {
        assertThrows(NetworkImageProtocolError::class.java) { HttpRangeImage(URI(it.url("/game.xiso").toString())) }
      }
    }
  }

  @Test fun sequentialDemandBatchesRangesAndStartsTheNextRangeBeforeItIsNeeded() {
    val data = ByteArray(31) { it.toByte() }
    server { request ->
      val (first, last) = request.getHeader("Range")!!.removePrefix("bytes=").split('-').map(String::toInt)
      MockResponse().setResponseCode(206)
        .addHeader("Content-Range", "bytes $first-$last/${data.size}")
        .addHeader("ETag", "\"test\"")
        .setBody(Buffer().write(data, first, last - first + 1))
    }.use { server ->
      NetworkImage({ HttpRangeImage(URI(server.url("/game.xiso").toString())) },
        blockSize = 4, cacheBytes = 24, readAheadBlocks = 3).use { image ->
        val out = ByteArray(4)
        image.read(0, out.size, out)
        image.read(4, out.size, out)
        assertArrayEquals(data.copyOfRange(4, 8), out)
        image.read(8, out.size, out)
        image.read(12, out.size, out)

        val ranges = List(4) { server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Range") }
        assertEquals(listOf("bytes=0-0", "bytes=0-3", "bytes=4-15", "bytes=16-27"), ranges)
        image.read(16, out.size, out)
        assertArrayEquals(data.copyOfRange(16, 20), out)
        image.read(24, out.size, out)
        assertTrue(image.fetchedBytes in 28L..31L)
        assertEquals(24L, image.peakCacheBytes)

        assertEquals(3, image.read(28, out.size, out))
        assertArrayEquals(data.copyOfRange(28, 31), out.copyOf(3))
      }
    }
  }

  @Test fun demandCanConsumeACompleteBlockWhileTheRestOfTheRangeIsStillInFlight() {
    val data = ByteArray(31) { it.toByte() }
    val releaseTail = CountDownLatch(1)
    val foreground = source(data, mutableListOf())
    val stream = object : ReadAheadImageStream, NetworkImageStream by foreground {
      override fun range(offset: Long, target: ByteArray) = object : NetworkImageRange {
        override fun read(blockSize: Int, onBlock: (Int) -> Unit) {
          val first = offset.toInt()
          data.copyInto(target, 0, first, first + blockSize)
          onBlock(blockSize)
          if (!releaseTail.await(5, TimeUnit.SECONDS)) throw IOException("Tail was never released")
          copyRange(data, offset, target, blockSize, onBlock, start = blockSize)
        }

        override fun cancel() { releaseTail.countDown() }
      }
    }
    val reader = Executors.newSingleThreadExecutor()
    try {
      NetworkImage({ stream }, blockSize = 4, cacheBytes = 24, readAheadBlocks = 3).use { image ->
        val out = ByteArray(4)
        image.read(0, 4, out)
        assertEquals(4, reader.submit<Int> { image.read(4, 4, out) }.get(2, TimeUnit.SECONDS))
        assertArrayEquals(data.copyOfRange(4, 8), out)
        assertEquals(8L, image.fetchedBytes)
        releaseTail.countDown()
        image.read(8, 4, out)
        assertArrayEquals(data.copyOfRange(8, 12), out)
      }
    } finally {
      releaseTail.countDown()
      reader.shutdownNow()
    }
  }

  @Test fun distantDemandCancelsAnInFlightRange() {
    val data = ByteArray(64) { it.toByte() }
    val running = CountDownLatch(1)
    val cancelled = CountDownLatch(1)
    val demand = mutableListOf<Long>()
    val foreground = source(data, demand)
    val stream = object : ReadAheadImageStream, NetworkImageStream by foreground {
      override fun range(offset: Long, target: ByteArray) = object : NetworkImageRange {
        override fun read(blockSize: Int, onBlock: (Int) -> Unit) {
          if (offset == 4L) {
            copyRange(data, offset, target, blockSize, onBlock)
            return
          }
          running.countDown()
          if (!cancelled.await(5, TimeUnit.SECONDS)) throw IOException("Prefetch timed out")
          throw IOException("Cancelled")
        }

        override fun cancel() { cancelled.countDown() }
      }
    }
    NetworkImage({ stream }, blockSize = 4, cacheBytes = 24, readAheadBlocks = 3).use { image ->
      val out = ByteArray(4)
      image.read(0, 4, out)
      image.read(4, 4, out)
      image.read(8, 4, out)
      image.read(12, 4, out)
      assertTrue(running.await(3, TimeUnit.SECONDS))
      image.read(52, 4, out)
      assertEquals(0L, cancelled.count)
      assertEquals(listOf(0L, 52L), demand)
      assertArrayEquals(data.copyOfRange(52, 56), out)
    }
  }

  @Test fun speculativeFailureFallsBackButAnObservedVersionChangeInvalidatesTheCache() {
    for (replaced in listOf(false, true)) {
      val data = ByteArray(64) { it.toByte() }
      val demand = mutableListOf<Long>()
      val releaseFailure = CountDownLatch(1)
      val foreground = source(data, demand)
      val stream = object : ReadAheadImageStream, NetworkImageStream by foreground {
        override fun range(offset: Long, target: ByteArray) = object : NetworkImageRange {
          override fun read(blockSize: Int, onBlock: (Int) -> Unit) {
            if (offset != 4L) {
              if (!releaseFailure.await(5, TimeUnit.SECONDS)) throw IOException("Failure was never released")
              throw if (replaced) NetworkImageChanged() else IOException("Timeout")
            }
            copyRange(data, offset, target, blockSize, onBlock)
          }
          override fun cancel() = Unit
        }
      }
      NetworkImage({ stream }, blockSize = 4, cacheBytes = 24, readAheadBlocks = 3).use { image ->
        val out = ByteArray(4)
        image.read(0, 4, out)
        image.read(4, 4, out)
        image.read(8, 4, out)
        image.read(12, 4, out)
        releaseFailure.countDown()
        if (replaced) {
          assertThrows(NetworkImageChanged::class.java) { image.read(16, 4, out) }
          assertThrows(NetworkImageChanged::class.java) { image.read(4, 4, out) }
          assertEquals(listOf(0L), demand)
        } else {
          image.read(16, 4, out)
          assertArrayEquals(data.copyOfRange(16, 20), out)
          assertEquals(listOf(0L, 16L), demand)
          assertEquals(0, image.reconnects)
        }
      }
    }
  }

  private fun copyRange(data: ByteArray, offset: Long, target: ByteArray, blockSize: Int,
    onBlock: (Int) -> Unit, start: Int = 0) {
    for (from in start until target.size step blockSize) {
      val end = from + minOf(blockSize, target.size - from)
      data.copyInto(target, from, offset.toInt() + from, offset.toInt() + end)
      onBlock(end)
    }
  }

  private fun server(handle: (RecordedRequest) -> MockResponse): MockWebServer = MockWebServer().apply {
    dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest) = handle(request)
    }
    start()
  }

  private fun source(data: ByteArray, calls: MutableList<Long>, id: String = "original",
    fail: (Long) -> Boolean = { false }) = object : NetworkImageStream {
    override val version = NetworkImageVersion(data.size.toLong(), id)
    override fun read(offset: Long, target: ByteArray) {
      calls += offset
      if (fail(offset)) throw IOException("offline")
      data.copyInto(target, 0, offset.toInt(), offset.toInt() + target.size)
    }

    override fun close() = Unit
  }
}
