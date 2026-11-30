package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudSaveLayoutTest {
  @Test fun gameNameIsReadableAndPreservesEdition() {
    val name = CloudSaveLayout.gameDirectory("Burnout 3: Takedown", "4541005B.2")
    assertEquals("Burnout 3 - Takedown [4541005B.2]", name)
    assertEquals("Burnout 3 - Takedown" to "4541005B.2", CloudSaveLayout.game(name))
    assertNull(CloudSaveLayout.game("Other folders"))
    assertEquals(1, CloudSaveLayout.slot(CloudSaveLayout.slotDirectory(SaveStateStore.CLOUD_SLOT)))
  }

  @Test fun datedNamesRemainCompatibleWithLegacyArchives() {
    val stem = "BF-4541005B.2-1"
    val dated = CloudSaveLayout.archiveStem(stem, 0)
    assertEquals("1970-01-01 00-00-00 UTC -- $stem", dated)
    assertEquals(stem, CloudSaveLayout.technicalName(dated))
    assertEquals(stem, CloudSaveLayout.technicalName(stem))
  }
}
