package com.rfandango.haku_x.data

import java.io.File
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
    assertTrue(LibraryArtwork.missingMarker(cache.root, pal).name.endsWith("-${XdbArtworkEditions.VERSION}.missing"))
  }

  @Test fun missingNorthAmericanCoversUseTheCatalogsEuropeanArt() {
    for ((id, expected) in mapOf(0x5655001aL to "VN/006", 0x4541002eL to "EA/042")) {
      assertEquals(expected, LibraryArtwork.catalogDirectory(LibraryArtwork.artworkTitleId(id)))
      assertFalse(LibraryArtwork.missingMarker(cache.root, id).name == id.toString(16) + ".missing")
    }
  }

  @Test fun editionsAreFallbacksAfterTheExistingRoute() {
    assertEquals(listOf("SE/010", "IG/024"), LibraryArtwork.artworkPaths(0x5345000aL))
    assertEquals(listOf("TT/163", "TT/130"), LibraryArtwork.artworkPaths(0x545400a3L))
    assertEquals(listOf("MS/045"), LibraryArtwork.artworkPaths(0x54430001L))
    assertEquals(listOf("EA/042"), LibraryArtwork.artworkPaths(0x4541002eL))
    assertEquals(listOf("VN/006"), LibraryArtwork.artworkPaths(0x5655001aL))
    assertEquals(listOf("EA/091"), LibraryArtwork.artworkPaths(0x4541005bL))
    assertEquals(listOf("ZZ/65535"), LibraryArtwork.artworkPaths(0x5a5affffL))
    assertTrue(LibraryArtwork.artworkPaths(0xfa000019L).isEmpty())
  }

  @Test fun editionLookupDoesNotInheritAnOldDirectMiss() {
    cache.newFile("5345000a.missing")
    val marker = LibraryArtwork.missingMarker(cache.root, 0x5345000aL)
    assertFalse(marker.exists())
    assertTrue(marker.name.contains(XdbArtworkEditions.VERSION))
    assertEquals(marker, LibraryArtwork.missingMarker(cache.root, 0x5345000aL))
  }

  @Test fun movesDownloadedCoversOutOfCacheWithoutEvictingLargeLibraries() {
    val storage = cache.newFolder("no_backup")
    val old = cache.newFolder("cover-art-v1")
    val covers = (1..200).associate { id -> (0x4d530000L + id).toString(16) + ".jpg" to "cover-$id" }
    covers.forEach { (name, bytes) -> File(old, name).writeText(bytes) }
    val missing = File(old, "4d5300ff.missing").apply { createNewFile() }
    val partial = File(old, "download-example.tmp").apply { writeText("partial") }

    val stored = LibraryArtwork.coverDirectory(storage, cache.root)
    assertEquals(covers, stored.listFiles()!!.associate { it.name to it.readText() })
    assertFalse(File(old, "4d530001.jpg").exists())
    assertTrue(missing.isFile)
    assertTrue(partial.isFile)

    assertTrue(old.deleteRecursively())
    assertEquals(covers, LibraryArtwork.coverDirectory(storage, cache.root).listFiles()!!
      .associate { it.name to it.readText() })
  }

  @Test fun migrationKeepsTheCoverAlreadyInPermanentStorage() {
    val storage = cache.newFolder("no_backup")
    val stored = LibraryArtwork.coverDirectory(storage, cache.root)
    val latest = File(stored, "4d530001.jpg").apply { writeText("latest") }
    val old = cache.newFolder("cover-art-v1")
    File(old, latest.name).writeText("older")

    LibraryArtwork.coverDirectory(storage, cache.root)
    assertEquals("latest", latest.readText())
  }
}
