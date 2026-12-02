package com.rfandango.haku_x.data.hdd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class BackupRestoreTest {
  @get:Rule val tmp = TemporaryFolder()

  private fun write(root: File, path: String, text: String) = File(root, path).apply {
    parentFile!!.mkdirs()
    writeText(text)
  }

  private fun backup(): ByteArray {
    val source = tmp.newFolder("source")
    write(source, "hdd/partition1/UDATA/4541005b/driver/save.bin", "imported-game")
    write(source, "states/4541005B.2/slot1.hxs", "imported-slot")
    return ByteArrayOutputStream().apply {
      Backup.write(this, source, states = true, caches = false) { _, _, _ -> }
    }.toByteArray()
  }

  @Test fun completeBackupReplacesDataAndKeepsOmittedCache() {
    val destination = tmp.newFolder("app-files", "native")
    val cache = write(destination, "hdd/partition3/cached.bin", "keep-cache")
    val save = write(destination, "hdd/partition1/UDATA/4541005b/driver/save.bin", "original-game")
    val slot = write(destination, "states/4541005B.2/slot1.hxs", "original-slot")
    val archive = backup()
    Backup.restore(archive.inputStream(), archive.size.toLong(), destination) { _, _, _ -> }
    assertEquals("keep-cache", cache.readText())
    assertEquals("imported-game", save.readText())
    assertEquals("imported-slot", slot.readText())
  }

  @Test fun truncatedBackupLeavesHddAndOccupiedSlotIntact() {
    val destination = tmp.newFolder("app-files", "native")
    val save = write(destination, "hdd/partition1/UDATA/4541005b/driver/save.bin", "original-game")
    val slot = write(destination, "states/4541005B.2/slot1.hxs", "original-slot")
    val archive = backup().dropLast(12).toByteArray()
    assertThrows(IOException::class.java) {
      Backup.restore(archive.inputStream(), archive.size.toLong(), destination) { _, _, _ -> }
    }
    assertEquals("original-game", save.readText())
    assertEquals("original-slot", slot.readText())
  }

  @Test fun protectedSlotBlocksWholeRestoreBeforeAnyDataChanges() {
    val destination = tmp.newFolder("app-files", "native")
    val save = write(destination, "hdd/partition1/UDATA/4541005b/driver/save.bin", "original-game")
    val slot = write(destination, "states/4541005B.2/slot1.hxs", "original-slot")
    write(destination, "states/4541005B.2/slot1.properties", "protected=true\n")
    val archive = backup()
    assertThrows(IOException::class.java) {
      Backup.restore(archive.inputStream(), archive.size.toLong(), destination) { _, _, _ -> }
    }
    assertEquals("original-game", save.readText())
    assertEquals("original-slot", slot.readText())
  }
}
