package com.rfandango.haku_x.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModFilesTest {
  private val graphics = ModInfo("user:graphics", "Graphics", "", "", emptyList())
  private val translation = ModInfo("user:translation", "Translation", "", "", emptyList())
  private val conflict = "media/font.xpr"
  private val files = listOf(
    ModFile(graphics, "media/font.xpr", "graphics font"),
    ModFile(graphics, "media/tiles.xpr", "graphics tiles"),
    ModFile(translation, "MEDIA\\FONT.XPR", "translation font"),
    ModFile(translation, "media/text.xpr", "translation text"),
  )

  @Test fun picksOnlyTheConflictingFileAndKeepsAutomaticOrder() {
    val default = ModFiles.conflicts(files, emptyMap()).single()
    assertEquals(conflict, default.key)
    assertEquals(listOf(graphics, translation), default.providers)
    assertEquals(translation, default.active)
    assertEquals(files, ModFiles.apply(files, emptyMap()))

    val preference = mapOf(conflict to graphics.id)
    val chosen = ModFiles.conflicts(files, preference).single()
    assertEquals(graphics, chosen.active)
    assertEquals(translation, chosen.automatic)
    assertEquals(listOf("graphics font", "graphics tiles", "translation text"),
      ModFiles.apply(files, preference).map { it.value })
  }

  @Test fun fallsBackWhenChosenProviderIsDisabledOrLosesTheFile() {
    val preference = mapOf(conflict to graphics.id)
    val remaining = files.drop(1)
    assertTrue(ModFiles.conflicts(remaining, preference).isEmpty())
    assertEquals(remaining, ModFiles.apply(remaining, preference))
    val obsolete = mapOf(conflict to "user:removed")
    assertNull(ModFiles.conflicts(files, obsolete).single().preferred)
    assertEquals(files, ModFiles.apply(files, obsolete))
  }

  @Test fun keepsFileChoicesSeparateFromFlagsAndOtherRevisions() {
    val first = "4D530031.3"
    val second = "4D530031.4"
    val key = "$first/file/$conflict"
    val json = JSONObject().put(key, graphics.id).put("$first/mod/${graphics.id}", true)
      .put("$first/cheat/Timer", true).put("$second/file/$conflict", translation.id)
    val snapshot = ModChoices.Snapshot(first, json)
    assertTrue(snapshot.mod(graphics.id))
    assertTrue(snapshot.cheat("Timer"))
    assertEquals(mapOf(conflict to graphics.id), snapshot.files)
    assertEquals(mapOf(conflict to translation.id), ModChoices.Snapshot(second, json).files)
    assertTrue(ModChoices.validFileEntry(key, graphics.id))
    assertFalse(ModChoices.validFileEntry("$first/mod/font", graphics.id))
    assertFalse(ModChoices.validFileEntry("$first/file/../font", graphics.id))
  }
}
