package com.rfandango.haku_x.data

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StateLoadTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun headerTakesPriorityAndFallbackOnlyAppliesToMatchingFile() {
    val now = XboxMemory.StateHeader(64, "3.3.0")
    assertFalse(StateLoad.warn(now, "old:12", 12L, "3.3.0"))
    assertTrue(StateLoad.warn(now.copy(version = "3.2.6"), null, 12L, "3.3.0"))
    assertTrue(StateLoad.warn(now.copy(version = null), "old:12", 12L, "3.3.0"))
    assertFalse(StateLoad.warn(null, "old:11", 12L, "3.3.0"))
  }

  @Test fun damagedOrForeignStateCannotReachUndoEvenAfterConfirmation() {
    for (quick in listOf(false, true)) for (accepted in listOf(null, 128)) {
      for (err in listOf("other disc", "cut short", "bad CRC")) {
        assertEquals(StateLoad.Error(err), StateLoad.next(64, 128, accepted, quick) {
          assertEquals(128, it)
          err
        })
      }
    }
  }

  @Test fun recheckAfterDialogPreservesQuickInBothDirections() {
    for (current in XboxMemory.values) for (quick in listOf(false, true)) {
      val other = if (current == 64) 128 else 64
      val checks = mutableListOf<Int>()
      val verify: (Int) -> String? = { checks.add(it); null }
      assertEquals(StateLoad.ConfirmRam(other), StateLoad.next(current, other, null, quick, verify))
      assertEquals(StateLoad.Ready(other, quick), StateLoad.next(current, other, other, quick, verify))
      assertEquals(listOf(other, other), checks)
      assertEquals(StateLoad.Ready(current, quick), StateLoad.next(current, null, null, quick, verify))
    }
  }

  @Test fun failedOrInterruptedWriteLeavesPreviousUndoAndOtherGameIntact() {
    val undo = folder.newFile("checkpoint.hxs").apply { writeText("previous") }
    val other = folder.newFile("other.hxs").apply { writeText("other") }
    val save: (String) -> String? = { File(it).writeText("next"); null }
    assertEquals("failed", StateLoad.replaceUndo(undo, { "failed" }, { error("must skip") }))
    assertEquals("previous", undo.readText())
    assertEquals("corrupt", StateLoad.replaceUndo(undo, save, { "corrupt" }))
    assertEquals("previous", undo.readText())
    assertTrue(runCatching { StateLoad.replaceUndo(undo, save, { error("interrupted") }) }.isFailure)
    assertEquals("previous", undo.readText())
    assertNull(StateLoad.replaceUndo(undo, save, { assertEquals("next", File(it).readText()); null }))
    assertEquals("next", undo.readText())
    assertEquals("other", other.readText())
    assertEquals(2, folder.root.listFiles()!!.size)
  }
}
