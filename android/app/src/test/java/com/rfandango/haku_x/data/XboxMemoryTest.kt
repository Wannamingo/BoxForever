package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class XboxMemoryTest {
  @Test fun sandsOfTimeDefaultsTo128MiBByTitleId() {
    assertEquals(128, XboxMemory.configured("5553001D.42753", null))
    assertEquals(128, XboxMemory.configured("5553001d.1", null))
    assertEquals(128, XboxMemory.configured("5553001D.42753", "96"))
  }

  @Test fun otherGamesDefaultToRetailMemory() {
    assertEquals(64, XboxMemory.configured("5553001C.1", null))
    assertEquals(64, XboxMemory.configured("path:5553001D.iso", null))
    assertEquals(64, XboxMemory.configured(null, null))
  }

  @Test fun explicitMemorySelectionTakesPrecedence() {
    assertEquals(64, XboxMemory.configured("5553001D.42753", "64"))
    assertEquals(128, XboxMemory.configured("5553001C.1", "128"))
  }

  @get:Rule val folder = TemporaryFolder()

  private fun state(version: String, length: Int = 258) = folder.newFile().also {
    val bytes = ByteBuffer.allocate(300).order(ByteOrder.LITTLE_ENDIAN)
    bytes.putInt(0x31535848).putInt(1).putInt(length).putInt(0x4156003b)
    bytes.putInt(176, 64 shl 20)
    bytes.position(197)
    bytes.put(version.toByteArray(Charsets.US_ASCII))
    it.writeBytes(bytes.array())
  }

  @Test fun migratedSlotHasNoPreferencesButDoesCarryTheWriterVersion() {
    for (version in listOf("3.2.6", "3.2.6-ZeroFG-QA")) {
      val file = state(version)
      val header = requireNotNull(XboxMemory.savedHeader(file, 0x4156003b))
      assertEquals(64, header.ramMb)
      assertEquals(version, header.version)
      assertEquals(true, header.fromOtherBuild("3.3.0"))
      assertEquals(false, header.fromOtherBuild(version))
      assertEquals(null, XboxMemory.savedHeader(file, 0x4541005b))
    }
  }

  @Test fun neverReadVersionOutsideHeaderOrPastNul() {
    assertEquals(null, XboxMemory.savedHeader(state("other", 168))?.version)
    assertEquals(64, XboxMemory.savedRamMb(state("", 168)))
    assertEquals(null, XboxMemory.savedHeader(state("other", 167)))
    assertEquals(null, XboxMemory.savedHeader(state("other", 300)))
    assertEquals(null, XboxMemory.savedHeader(state(""))?.version)
    assertEquals("3.3.0", XboxMemory.savedHeader(state("3.3.0\u0000other"))?.version)
  }
}
