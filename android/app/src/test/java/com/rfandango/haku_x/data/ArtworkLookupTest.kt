package com.rfandango.haku_x.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkLookupTest {
  private val paths = listOf("SE/010", "IG/024")
  private val thumbnail = "cover_front_thumbnail.jpg"
  private val full = "cover_front.jpg"
  private fun missing() = MockResponse().setResponseCode(404)
  private fun image(body: String = "valid") = MockResponse().setHeader("Content-Type", "image/jpeg").setBody(body)

  private fun lookup(server: MockWebServer) = ArtworkLookup.download(server.url("/").toString().trimEnd('/'), paths) {
    it.inputStream.bufferedReader().use { input -> input.readText() }.takeIf { value -> value == "valid" }
  }

  private fun requests(server: MockWebServer) = (1..server.requestCount).map {
    server.takeRequest(1, TimeUnit.SECONDS)?.path
  }

  @Test fun originalThumbnailWinsWithoutRequestingAnotherEdition() {
    MockWebServer().use { server ->
      server.enqueue(image())
      assertEquals(ArtworkLookup.Result.Found("valid"), lookup(server))
      assertEquals(listOf("/SE/010/$thumbnail"), requests(server))
    }
  }

  @Test fun originalFullCoverWinsBeforeAnotherEdition() {
    MockWebServer().use { server ->
      server.enqueue(missing())
      server.enqueue(image())
      assertEquals(ArtworkLookup.Result.Found("valid"), lookup(server))
      assertEquals(listOf("/SE/010/$thumbnail", "/SE/010/$full"), requests(server))
    }
  }

  @Test fun two404sAllowTheCatalogEdition() {
    MockWebServer().use { server ->
      server.enqueue(missing())
      server.enqueue(missing())
      server.enqueue(image())
      assertEquals(ArtworkLookup.Result.Found("valid"), lookup(server))
      assertEquals(listOf("/SE/010/$thumbnail", "/SE/010/$full", "/IG/024/$thumbnail"), requests(server))
    }
  }

  @Test fun negativeCacheResultRequiresEveryCandidateToReturn404() {
    MockWebServer().use { server ->
      repeat(4) { server.enqueue(missing()) }
      assertEquals(ArtworkLookup.Result.NotFound, lookup(server))
      assertEquals(4, server.requestCount)
    }
  }

  @Test fun serverErrorDoesNotBecomeAMissOrSelectAnotherEdition() {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setResponseCode(503))
      assertEquals(ArtworkLookup.Result.Unavailable, lookup(server))
      assertEquals(1, server.requestCount)
    }
  }

  @Test fun invalidImageStillAllowsTheOriginalFullCover() {
    MockWebServer().use { server ->
      server.enqueue(image("corrupt"))
      server.enqueue(image())
      assertEquals(ArtworkLookup.Result.Found("valid"), lookup(server))
      assertEquals(listOf("/SE/010/$thumbnail", "/SE/010/$full"), requests(server))
    }
  }

  @Test fun invalidImageIsNotA404AndDoesNotTriggerEditionFallback() {
    MockWebServer().use { server ->
      server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("error"))
      server.enqueue(missing())
      assertEquals(ArtworkLookup.Result.Unavailable, lookup(server))
      assertEquals(2, server.requestCount)
    }
  }

  @Test fun readFailureDoesNotBecomeAMiss() {
    MockWebServer().use { server ->
      server.enqueue(image())
      val result = ArtworkLookup.download<String>(server.url("/").toString().trimEnd('/'), paths) {
        throw IOException("connection lost during image read")
      }
      assertEquals(ArtworkLookup.Result.Unavailable, result)
      assertEquals(1, server.requestCount)
    }
  }
}
