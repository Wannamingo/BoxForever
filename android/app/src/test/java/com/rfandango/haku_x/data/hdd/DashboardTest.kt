package com.rfandango.haku_x.data.hdd

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DashboardTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun installsNestedArchiveAndPreservesOtherSystemFiles() {
    val root = folder.newFolder()
    val c = Dashboard.cDrive(root).apply { mkdirs() }
    c.resolve("XODash").mkdir()
    c.resolve("XODash/keep.txt").writeText("system")
    val zip = archive(
      "C/xboxdash.xbe" to "XBEH-fixture",
      "C/xodash/new.txt" to "added",
      "C/../escaped.txt" to "skip",
    )
    val result = Dashboard.install({ zip.inputStream() }, root) { _, _, _ -> }
    assertTrue(Dashboard.installed(root))
    assertEquals(2, result.files)
    assertEquals("system", c.resolve("XODash/keep.txt").readText())
    assertEquals("added", c.resolve("XODash/new.txt").readText())
    assertEquals(listOf("C/../escaped.txt"), result.skipped)
    assertFalse(root.resolve("escaped.txt").exists())
  }

  @Test fun invalidExecutableLeavesInstalledDashboardUnchanged() {
    val root = folder.newFolder()
    val c = Dashboard.cDrive(root).apply { mkdirs() }
    c.resolve("xboxdash.xbe").writeText("XBEH-original")
    val zip = archive("xboxdash.xbe" to "wrong", "new.txt" to "new")
    assertThrows(IOException::class.java) {
      Dashboard.install({ zip.inputStream() }, root) { _, _, _ -> }
    }
    assertEquals("XBEH-original", c.resolve("xboxdash.xbe").readText())
    assertFalse(c.resolve("new.txt").exists())
  }

  private fun archive(vararg files: Pair<String, String>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
      for ((name, data) in files) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data.toByteArray())
        zip.closeEntry()
      }
    }
    return bytes.toByteArray()
  }
}
