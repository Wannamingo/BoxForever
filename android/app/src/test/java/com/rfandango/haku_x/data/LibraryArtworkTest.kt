package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryArtworkTest {
  @get:Rule val cache = TemporaryFolder()

  @Test fun resolvesXboxPublisherAndDecimalTitleNumber() {
    assertEquals("EA/091", LibraryArtwork.catalogDirectory(0x4541005bL))
    assertEquals("MS/004", LibraryArtwork.catalogDirectory(0x4d530004L))
  }

  @Test fun ignoresUnknownAndHomebrewTitleIds() {
    assertNull(LibraryArtwork.catalogDirectory(0))
    assertNull(LibraryArtwork.catalogDirectory(0xfa000019L))
    assertNull(LibraryArtwork.catalogDirectory(0x1_4541005bL))
  }

  @Test fun deadOrAlive3UsesPalArtworkDespiteOldNtscCacheMiss() {
    val ntsc = 0x54430001L
    val pal = 0x4d53002dL
    assertEquals("TC/001", LibraryArtwork.catalogDirectory(ntsc))
    assertEquals("MS/045", LibraryArtwork.catalogDirectory(LibraryArtwork.artworkTitleId(ntsc)))
    assertEquals(pal, LibraryArtwork.artworkTitleId(pal))

    cache.newFile("54430001.missing")
    val current = LibraryArtwork.missingMarker(cache.root, ntsc)
    assertFalse(current.exists())
    assertTrue(current.createNewFile())
    assertEquals(current, LibraryArtwork.missingMarker(cache.root, ntsc))
    assertEquals("4d53002d.missing", LibraryArtwork.missingMarker(cache.root, pal).name)
  }

  @Test fun missingNorthAmericanCoversUseTheCatalogsEuropeanArt() {
    for ((id, expected) in mapOf(0x5655001aL to "VN/006", 0x4541002eL to "EA/042")) {
      assertEquals(expected, LibraryArtwork.catalogDirectory(LibraryArtwork.artworkTitleId(id)))
      assertFalse(LibraryArtwork.missingMarker(cache.root, id).name == id.toString(16) + ".missing")
    }
  }
}
