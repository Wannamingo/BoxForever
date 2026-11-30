package com.rfandango.haku_x.data

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SlotArchiveTest {
  @get:Rule val folder = TemporaryFolder()

  private fun state(version: Int, corrupt: Boolean = false): File {
    val cache = ByteBuffer.allocate(4 + 16 + 288).order(ByteOrder.LITTLE_ENDIAN)
    cache.putInt(1).putInt(if (version == 1) 3 else 1).putInt(0).putInt(0).putInt(1)
    cache.position(cache.capacity() - 16)
    cache.put(ByteArray(16) { it.toByte() })
    val crc = CRC32().apply { update(cache.array()) }.value.toInt()
    val document = ByteBuffer.allocate(52 + cache.capacity()).order(ByteOrder.LITTLE_ENDIAN)
    document.putInt(0x31535848).putInt(1).putInt(4).putInt(0x4541005B)
    document.putInt(1).putInt(0x48434143).putInt(version)
    document.putLong(52).putLong(cache.capacity().toLong()).putInt(if (corrupt) crc + 1 else crc).putInt(0)
    document.put(cache.array())
    return folder.newFile().apply { writeBytes(document.array()) }
  }

  @Test fun readsOnlyTheReferencedCacheBlobInBothFormats() {
    for (version in 1..2) {
      assertEquals(setOf("000102030405060708090a0b0c0d0e0f"), SlotArchive.references(state(version), "4541005B.2"))
    }
  }

  @Test fun rejectsWrongTitleAndDamagedCacheTable() {
    assertThrows(IllegalArgumentException::class.java) { SlotArchive.references(state(2), "45410047.1") }
    assertThrows(IllegalArgumentException::class.java) { SlotArchive.references(state(2, true), "4541005B.2") }
  }

  @Test fun cloudScanAndArchiveWriterUseTheSameMillisecondTimestamp() {
    val file = state(2)
    val path = file.toPath()
    val timestamp = 1_790_000_000_731L
    Files.setLastModifiedTime(path, FileTime.fromMillis(timestamp))
    val listed = Files.readAttributes(path, BasicFileAttributes::class.java).lastModifiedTime()
    val archiveVersion = SlotArchive.version(file)
    assertEquals(timestamp, archiveVersion.time)
    assertEquals(SlotArchive.version(file, listed), archiveVersion)
  }
}
