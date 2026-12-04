package com.rfandango.haku_x.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RewindHistoryTest {
  @get:Rule val folder = TemporaryFolder()

  private fun point(history: RewindHistory, timeMs: Long, blobId: Byte): RewindHistory.Point {
    val section = ByteBuffer.allocate(4 + 16 + 288).order(ByteOrder.LITTLE_ENDIAN)
    section.putInt(1).putInt(1).putInt(0).putInt(0).putInt(1)
    section.position(section.capacity() - 16)
    section.put(ByteArray(16) { blobId })
    val crc = CRC32().apply { update(section.array()) }.value.toInt()
    val state = ByteBuffer.allocate(52 + section.capacity()).order(ByteOrder.LITTLE_ENDIAN)
    state.putInt(0x31535848).putInt(1).putInt(4).putInt(0x4541005B)
    state.putInt(1).putInt(0x48434143).putInt(2)
    state.putLong(52).putLong(section.capacity().toLong()).putInt(crc).putInt(0)
    state.put(section.array())
    return history.point(timeMs).apply { this.state.writeBytes(state.array()); preview.writeText("preview") }
  }

  @Test fun branchKeepsEarlierPointsAndRetiresOnlyUnreferencedFiles() {
    val history = RewindHistory(folder.newFolder()).also { it.prepare() }
    val first = point(history, 1000, 0x11)
    val previous = point(history, 3500, 0x11)
    val future = point(history, 6000, 0x22)
    val blobs = first.state.parentFile!!.resolve("blobs").apply { mkdir() }
    val shared = blobs.resolve("11".repeat(16) + ".gz").apply { writeText("shared") }
    val futureOnly = blobs.resolve("22".repeat(16) + ".gz").apply { writeText("future") }
    assertEquals(previous, history.restoredPoint(previous.state.absolutePath))
    assertNull(RewindHistory(folder.newFolder()).restoredPoint(previous.state.absolutePath))
    assertEquals(listOf(first, previous, future), history.trim(6300))
    assertEquals(listOf(first, previous), history.trim(previous.timeMs, cutFuture = true))
    assertTrue(shared.isFile)
    assertFalse(future.state.exists() || future.preview.exists() || futureOnly.exists())
    assertFalse(history.missingBlobs(first))
    shared.delete()
    assertTrue(history.missingBlobs(first))
  }

  @Test fun discardsOlderPointsAndCapsHistorySize() {
    val history = RewindHistory(folder.newFolder()).also { it.prepare() }
    val points = (1..8).map { point(history, 1_000L * it, 0x11) }
    assertEquals(points.takeLast(5), history.trim(8_000))
    assertEquals(points.takeLast(4), history.trim(17_500))
    assertFalse(points.first().state.isFile)
    assertFalse(points.first().preview.isFile)
  }
}
