package com.rfandango.haku_x.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SaveStateProtectionTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun bulkDeleteKeepsProtectedSlotAndSharedBlobs() {
    val states = temporary.newFolder("states")
    val game = File(states, "4D530031.3").apply { mkdir() }
    val kept = File(game, "slot1.hxs").apply { writeText("protected") }
    val unprotected = File(game, "slot2.hxs").apply { writeText("unprotected") }
    val blobs = File(game, "blobs").apply { mkdir() }
    val blob = File(blobs, "shared").apply { writeText("cache") }
    val metadata = File(game, "slot1.properties").apply { writeText("name=Before the race\nprotected=true\n") }
    assertTrue(kept.setLastModified(1700000000000L))
    assertTrue(unprotected.setLastModified(1700000100000L))
    assertEquals(2, SaveStateStore.latestIn(game)?.slot)

    assertEquals(1, SaveStateStore.clearUnprotected(game))
    assertEquals("protected", kept.readText())
    assertTrue(metadata.isFile)
    assertEquals(1700000000000L, kept.lastModified())
    assertFalse(unprotected.exists())
    assertTrue(blob.isFile)
    assertEquals(1, SaveStateStore.latestIn(game)?.slot)

    metadata.writeText("protected=false\n")
    assertEquals(0, SaveStateStore.clearUnprotected(game))
    assertFalse(kept.exists())
    assertFalse(blobs.exists())
  }
}
