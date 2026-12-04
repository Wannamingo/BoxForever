package com.rfandango.haku_x.data

import java.io.IOException
import java.net.URI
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
