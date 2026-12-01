package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryArtworkTest {
  @Test fun resolvesXboxPublisherAndDecimalTitleNumber() {
    assertEquals("EA/091", LibraryArtwork.catalogDirectory(0x4541005bL))
    assertEquals("MS/004", LibraryArtwork.catalogDirectory(0x4d530004L))
  }

  @Test fun ignoresUnknownAndHomebrewTitleIds() {
    assertNull(LibraryArtwork.catalogDirectory(0))
    assertNull(LibraryArtwork.catalogDirectory(0xfa000019L))
    assertNull(LibraryArtwork.catalogDirectory(0x1_4541005bL))
  }
}
