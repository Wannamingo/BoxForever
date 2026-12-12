package com.rfandango.haku_x.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import java.util.concurrent.Executors

class ReportOutboxTest {
  @get:Rule val temporary = TemporaryFolder()
  private fun payload(id: String = UUID.randomUUID().toString()) =
    JSONObject().put("report_id", id).put("client", "boxforever-android").toString()

  @Test fun onlyConfirmedReportsEnterTheDurableQueueAndReceiptsSurviveReopening() {
    val directory = temporary.newFolder()
    val report = payload()
    val first = ReportOutbox(directory)
    first.snapshot("5553001D.42753", report)
    assertTrue(first.pending().isEmpty())
    first.enqueue(report)
    assertEquals(listOf(report), ReportOutbox(directory).pending())
    first.finish(report, "accepted-receipt")
    assertTrue(ReportOutbox(directory).pending().isEmpty())
    assertEquals(report, first.snapshot("5553001D.42753"))
    assertTrue(directory.listFiles()!!.any { it.readText().contains("accepted-receipt") })
  }

  @Test fun aRepeatedConfirmationCannotReplaceAnImmutablePayload() {
    val outbox = ReportOutbox(temporary.newFolder())
    val report = payload()
    outbox.enqueue(report)
    outbox.enqueue(report)
    assertEquals(1, outbox.pending().size)
    val changed = JSONObject(report).put("new", true).toString()
    assertThrows(IllegalStateException::class.java) { outbox.enqueue(changed) }
    assertEquals(listOf(report), outbox.pending())
  }

  @Test fun concurrentInstancesPreserveEveryConfirmedReport() {
    val directory = temporary.newFolder()
    val reports = List(12) { payload() }
    val pool = Executors.newFixedThreadPool(4)
    try {
      pool.invokeAll(reports.map { report -> java.util.concurrent.Callable { ReportOutbox(directory).enqueue(report) } })
        .forEach { it.get() }
    } finally { pool.shutdownNow() }
    assertEquals(reports.toSet(), ReportOutbox(directory).pending().toSet())
  }

  @Test fun rejectionIsRetainedLocallyAndAnInvalidIdCannotEscapeTheOutbox() {
    val directory = temporary.newFolder()
    val outbox = ReportOutbox(directory)
    val report = payload()
    outbox.enqueue(report)
    outbox.finish(report, null)
    assertTrue(outbox.pending().isEmpty())
    assertTrue(directory.listFiles()!!.any { it.name.startsWith("report-") && it.readText().contains("rejected") })
    assertThrows(IllegalArgumentException::class.java) { outbox.enqueue(payload("../outside")) }
  }
}
