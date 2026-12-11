package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Test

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
}
