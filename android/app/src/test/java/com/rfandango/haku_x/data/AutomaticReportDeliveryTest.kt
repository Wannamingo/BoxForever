package com.rfandango.haku_x.data

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class AutomaticReportDeliveryTest {
  @get:Rule val temporary = TemporaryFolder()
  private val http = OkHttpClient.Builder().retryOnConnectionFailure(false)
    .followRedirects(false).callTimeout(3, TimeUnit.SECONDS).build()

  @Test fun aLostReceiptLeavesTheSamePayloadQueuedForRetry() {
    MockWebServer().use { server ->
      server.start()
      val outbox = ReportOutbox(temporary.newFolder())
      val payload = JSONObject().put("report_id", UUID.randomUUID().toString()).toString()
      outbox.enqueue(payload)
      fun call() = http.newCall(Request.Builder().url(server.url("/api/reports"))
        .post(payload.toRequestBody()).build())
      server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
      assertThrows(IOException::class.java) { AutomaticCompatibilityReport.deliver(call()) }
      assertEquals(listOf(payload), outbox.pending())
      assertEquals(payload, server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8())
      val receipt = UUID.randomUUID().toString()
      server.enqueue(MockResponse().setResponseCode(202).setBody("{\"id\":\"$receipt\"}"))
      outbox.finish(payload, AutomaticCompatibilityReport.deliver(call()))
      assertEquals(payload, server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8())
      assertTrue(outbox.pending().isEmpty())
    }
  }

  @Test fun onlyAValidAcceptedReceiptFinishesDelivery() {
    MockWebServer().use { server ->
      server.start()
      for (body in listOf("{}", "{\"id\":\"invalid\"}", "x".repeat(1025))) {
        server.enqueue(MockResponse().setResponseCode(202).setBody(body))
        assertThrows(IOException::class.java) {
          AutomaticCompatibilityReport.deliver(http.newCall(Request.Builder().url(server.url("/")).build()))
        }
      }
    }
  }

  @Test fun permanentRejectionsAndTransientFailuresRemainDistinct() {
    MockWebServer().use { server ->
      server.start()
      for (code in listOf(400, 409, 413, 302)) {
        server.enqueue(MockResponse().setResponseCode(code))
        assertThrows(AutomaticCompatibilityReport.Rejected::class.java) {
          AutomaticCompatibilityReport.deliver(http.newCall(Request.Builder().url(server.url("/")).build()))
        }
      }
      for (code in listOf(408, 429, 500, 503)) {
        server.enqueue(MockResponse().setResponseCode(code))
        val error = assertThrows(IOException::class.java) {
          AutomaticCompatibilityReport.deliver(http.newCall(Request.Builder().url(server.url("/")).build()))
        }
        assertFalse(error is AutomaticCompatibilityReport.Rejected)
      }
    }
  }
}
