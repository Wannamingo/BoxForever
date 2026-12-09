package com.rfandango.haku_x.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryLaunchModeTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun legacySwitchAndExplicitChoiceArePreserved() {
    assertEquals(LibraryLaunchMode.ASK, LibraryLaunchMode.read(null, true))
    assertEquals(LibraryLaunchMode.START, LibraryLaunchMode.read(null, false))
    assertEquals(LibraryLaunchMode.RESUME, LibraryLaunchMode.read("resume", false))
    assertEquals(LibraryLaunchMode.START, LibraryLaunchMode.read("unknown", false))
    assertTrue(SettingsBackupFormat.portableKey("library_ui", LibraryPresentation.LAUNCH_MODE))
  }

  @Test fun savestateHeaderMustMatchTheSelectedTitle() {
    val file = folder.newFile("slot1.hxs")
    val title = 0xfe432123L
    val header = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
    header.putInt(0, 0x31535848)
    header.putInt(4, 1)
    header.putInt(8, 200)
    header.putInt(12, title.toInt())
    header.putInt(176, 128 shl 20)
    file.writeBytes(header.array())
    assertEquals(128, XboxMemory.savedRamMb(file, title))
    assertNull(XboxMemory.savedRamMb(file, 0x4d4a0012L))
    file.writeBytes(header.array().copyOf(190))
    assertNull(XboxMemory.savedRamMb(file, title))
  }
}
