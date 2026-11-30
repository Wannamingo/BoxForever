package com.rfandango.haku_x.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

class CsoImageTest {
  @get:Rule val tmp = TemporaryFolder()
  private val sector = 2048
  private val raw = ByteArray(sector) { (it * 37 + it / 7).toByte() }
  private val repeated = ByteArray(sector) { 0x31 }
  private val lz4 = byteArrayOf(0x1f, 0x31, 1, 0) + ByteArray(7) { 0xff.toByte() } +
    byteArrayOf(238.toByte(), 0x50) + ByteArray(5) { 0x31 }
  private val framed = int(lz4.size) + lz4

  @Test fun singleFilePickerCanUseOnlyTheMatchingStorageTree() {
    val id = "69F7-5240:Xbox/Split/Game.1.cso"
    assertTrue(GameDocuments.documentWithinTree(id, "69F7-5240:Xbox"))
    assertTrue(GameDocuments.documentWithinTree(id, "69F7-5240:"))
    assertFalse(GameDocuments.documentWithinTree(id, "69F7-5240:Xbo"))
    assertFalse(GameDocuments.documentWithinTree(id, "69F7-5241:"))
  }

  @Test fun readsMixedV2SectorsAndUnalignedSpans() {
    val frameStoredRaw = int(Int.MIN_VALUE or sector) + raw
    val files = image(2, listOf(framed to true, raw to false, frameStoredRaw to true, framed to true))
    useImage(files) { disc ->
      assertContents(disc, repeated + raw + raw + repeated)
    }
  }

  @Test fun readsV1DeflateWithOppositeRawBlockFlag() {
    val zipped = ByteArrayOutputStream()
    val deflater = Deflater(6, true)
    try {
      DeflaterOutputStream(zipped, deflater).use { it.write(repeated) }
    } finally { deflater.end() }
    val files = image(1, listOf(zipped.toByteArray() to true, raw to false, zipped.toByteArray() to true))
    useImage(files) { disc -> assertContents(disc, repeated + raw + repeated) }
  }

  @Test fun readsConcatenatedPartsAcrossTheIndexAndAcrossACompressedBlock() {
    val all = image(2, listOf(raw to false, framed to true, raw to false)).single()
    val cut = 40 + sector + 7 // inside the compressed sector, after its length prefix
    useImage(listOf(all.copyOfRange(0, 29), all.copyOfRange(29, cut), all.copyOfRange(cut, all.size))) { disc ->
      assertContents(disc, raw + repeated + raw)
    }
    assertThrows(EOFException::class.java) { useImage(listOf(all.copyOf(cut))) {} }
  }

  @Test fun readsRepackinatorPartRelativeOffsets() {
    val files = image(2, listOf(raw to false, framed to true, raw to false, framed to true), splitAt = 2)
    useImage(files) { disc -> assertContents(disc, raw + repeated + raw + repeated) }
    assertThrows(EOFException::class.java) { useImage(files.take(1)) {} }
  }

  @Test fun rejectsCorruptHeaderIndexAndCompressedSector() {
    val valid = image(2, listOf(raw to false, framed to true)).single()
    for (broken in listOf(
      valid.copyOf().apply { this[0] = 0 },
      valid.copyOf().apply { this[21] = 127 },
      valid.copyOf().apply { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putLong(8, Long.MAX_VALUE - 2047) },
      valid.copyOf().apply { ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(24, 2) },
    )) assertThrows(IOException::class.java) { useImage(listOf(broken)) {} }
    val badBlock = int(lz4.size) + lz4.copyOf().apply { this[2] = 0 }
    useImage(image(2, listOf(badBlock to true))) { disc ->
      assertThrows(IOException::class.java) { disc.read(0, sector, ByteArray(sector)) }
      assertThrows(IOException::class.java) { disc.read(0, sector, ByteArray(sector)) }
    }
  }

  private fun assertContents(disc: CsoImage, expected: ByteArray) {
    assertEquals(expected.size.toLong(), disc.length)
    val whole = ByteArray(expected.size)
    assertEquals(whole.size, disc.read(0, whole.size, whole))
    assertArrayEquals(expected, whole)
    val sample = ByteArray(31)
    assertEquals(31, disc.read(2035, sample.size, sample))
    assertArrayEquals(expected.copyOfRange(2035, 2066), sample)
    assertEquals(7, disc.read(disc.length - 7, sample.size, sample))
    assertArrayEquals(expected.takeLast(7).toByteArray(), sample.take(7).toByteArray())
    assertEquals(0, disc.read(disc.length, sample.size, sample))
  }

  private fun int(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

  private fun image(version: Int, sectors: List<Pair<ByteArray, Boolean>>, splitAt: Int = -1): List<ByteArray> {
    val headerSize = 24 + (sectors.size + 1) * 4
    val index = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)
    index.putInt(0x4f534943).putInt(24).putLong(sectors.size.toLong() * sector).putInt(sector)
    index.put(version.toByte()).put(2).putShort(0)
    val first = ByteArrayOutputStream()
    first.write(ByteArray(headerSize))
    val second = ByteArrayOutputStream()
    var part = first
    for ((i, pair) in sectors.withIndex()) {
      val (bytes, compressed) = pair
      if (i == splitAt) part = second
      part.write(ByteArray((-part.size()) and 3))
      val flag = if (compressed == (version == 2)) Int.MIN_VALUE else 0
      index.putInt(part.size() / 4 or flag)
      part.write(bytes)
    }
    index.putInt(part.size() / 4)
    val primary = first.toByteArray().also { index.array().copyInto(it) }
    return if (splitAt < 0) listOf(primary) else listOf(primary, second.toByteArray())
  }

  private fun useImage(files: List<ByteArray>, action: (CsoImage) -> Unit) {
    val handles = ArrayList<FileChannel>()
    try {
      for (contents in files) {
        val file = tmp.newFile().apply { writeBytes(contents) }
        handles += FileChannel.open(file.toPath())
      }
      CsoImage(handles).use(action)
    } finally { handles.forEach { it.close() } }
  }
}
