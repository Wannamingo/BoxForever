package com.rfandango.haku_x.data

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class BinaryPatchTest {
  @Test fun ipsAppliesLiteralAndRleWithTruncation() {
    val patch = "PATCH".toByteArray() + byteArrayOf(
      0, 0, 1, 0, 2, 'X'.code.toByte(), 'Y'.code.toByte(),
      0, 0, 4, 0, 0, 0, 3, '!'.code.toByte(),
    ) + "EOF".toByteArray() + byteArrayOf(0, 0, 6)
    assertArrayEquals(byteArrayOf(97, 88, 89, 0, 33, 33), BinaryPatch.ips("abc".toByteArray(), patch, 8))
    assertThrows(IllegalArgumentException::class.java) { BinaryPatch.ips("abc".toByteArray(), patch, 5) }
    assertThrows(IllegalArgumentException::class.java) { BinaryPatch.ips("abc".toByteArray(), patch.dropLast(1).toByteArray(), 8) }
  }

  @Test fun ipsAppliesPublishedRaymanRecordAtItsOriginalOffset() {
    val patch = Base64.getDecoder().decode("UEFUQ0gIwHgABQECAAAgRU9G")
    val base = ByteArray(0x8c080) { 0x7f }
    val result = BinaryPatch.ips(base, patch, base.size)
    assertArrayEquals(byteArrayOf(0x7f, 1, 2, 0, 0, 0x20, 0x7f), result.copyOfRange(0x8c077, 0x8c07e))
    assertEquals(0x7f.toByte(), base[0x8c078])
  }

  @Test fun bpsSupportsAllActionsAndOverlappingTargetCopies() {
    val source = "abcdef".toByteArray()
    val result = "abcXYefabababab".toByteArray()
    val actions = byteArrayOf(0x88.toByte(), 0x85.toByte(), 88, 89, 0x86.toByte(), 0x88.toByte(),
      0x86.toByte(), 0x8d.toByte(), 0x97.toByte(), 0x8e.toByte())
    val patch = bps(source, result, actions)
    assertEquals(GamePatchFormat.BPS, GamePatchFormat.detect(patch))
    assertArrayEquals(result, BinaryPatch.bps(source, patch, 32))
    assertThrows(IllegalArgumentException::class.java) { BinaryPatch.bps(source, patch, 8) }
  }

  @Test fun bpsRejectsWrongSourceBrokenPatchWrongTargetAndFutureCopy() {
    val source = "abc".toByteArray()
    val patch = bps(source, source, byteArrayOf(0x88.toByte()))
    assertThrows(IllegalArgumentException::class.java) { BinaryPatch.bps("xyz".toByteArray(), patch, 8) }
    assertThrows(IllegalArgumentException::class.java) {
      BinaryPatch.bps(source, patch.copyOf().apply { this[8] = 77 }, 8)
    }
    assertThrows(IllegalArgumentException::class.java) {
      BinaryPatch.bps(source, bps(source, "xyz".toByteArray(), byteArrayOf(0x88.toByte())), 8)
    }
    assertThrows(IllegalArgumentException::class.java) {
      BinaryPatch.bps(source, bps(source, source, byteArrayOf(0x8b.toByte(), 0x80.toByte())), 8)
    }
  }

  private fun bps(source: ByteArray, target: ByteArray, actions: ByteArray) = ByteArrayOutputStream().run {
    fun crc(bytes: ByteArray) {
      val value = CRC32().apply { update(bytes) }.value
      repeat(4) { write((value ushr (8 * it)).toInt()) }
    }
    write("BPS1".toByteArray())
    write(source.size or 0x80)
    write(target.size or 0x80)
    write(byteArrayOf(72, 0x80.toByte())) // 200 bytes of metadata
    write(ByteArray(200))
    write(actions)
    crc(source)
    crc(target)
    crc(toByteArray())
    toByteArray()
  }
}
