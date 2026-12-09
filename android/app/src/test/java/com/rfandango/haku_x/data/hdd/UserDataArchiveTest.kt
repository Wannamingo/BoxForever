package com.rfandango.haku_x.data.hdd

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UserDataArchiveTest {
  @get:Rule val temp = TemporaryFolder()

  private val id = "45410028"

  private fun put(e: File, path: String, data: String): File = File(e, path).apply {
    parentFile.mkdirs()
    writeText(data)
  }

  @Test fun verifiedSnapshotReplacesOnlySelectedUserData() {
    val source = temp.newFolder("source")
    val target = temp.newFolder("target")
    val sent = put(source, "UDATA/$id/PROFILE/Progress", "second race")
    val stale = put(target, "UDATA/$id/old/slot", "previous race")
    val other = put(target, "UDATA/4D570002/slot", "other game")
    val dlc = put(target, "TDATA/$id/content", "local title data")
    val archive = temp.newFile()
    val version = checkNotNull(UserDataArchive.version(source, id))
    sent.setLastModified(sent.lastModified() - 10_000)
    assertEquals(version, UserDataArchive.version(source, id))
    UserDataArchive.write(source, id, archive)
    val staged = UserDataArchive.stage(target, id, archive, version)
    UserDataArchive.install(target, id, staged)
    assertEquals(version, UserDataArchive.version(target, id))
    assertFalse(stale.exists())
    assertEquals("other game", other.readText())
    assertEquals("local title data", dlc.readText())
  }

  @Test fun invalidPayloadDoesNotTouchTheLiveSave() {
    val target = temp.newFolder("target")
    val previous = put(target, "UDATA/$id/progress", "already played")
    val original = checkNotNull(UserDataArchive.version(target, id))
    val archive = temp.newFile()
    ZipOutputStream(archive.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("TDATA/$id/progress"))
      zip.write("wrong area".toByteArray())
      zip.closeEntry()
    }
    assertThrows(IllegalArgumentException::class.java) { UserDataArchive.stage(target, id, archive, original) }
    val source = temp.newFolder("source")
    put(source, "UDATA/$id/progress", "different save")
    assertNotEquals(original, UserDataArchive.version(source, id))
    UserDataArchive.write(source, id, archive)
    assertThrows(IllegalArgumentException::class.java) { UserDataArchive.stage(target, id, archive, original) }
    assertEquals("already played", previous.readText())
  }
}
