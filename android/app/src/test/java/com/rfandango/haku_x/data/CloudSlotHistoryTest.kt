package com.rfandango.haku_x.data

import org.junit.Assert.*
import org.junit.Test

class CloudSlotHistoryTest {
  private val game = "4541005B.2"
  private val base = "1".repeat(64)
  private val left = "2".repeat(64)
  private val right = "3".repeat(64)
  private val next = "4".repeat(64)
  private val original = version(base)

  private fun version(sha: String, parent: String = "0") = CloudSlotHistory.Node(sha, sha, setOf(parent))

  private fun resolve(sha: String, parents: Set<String>): CloudSlotHistory.Node {
    val bytes = CloudSlotHistory.encode(game, sha, parents)
    return CloudSlotHistory.decode(game, CloudSlotHistory.id(bytes), bytes)
  }

  @Test fun independentOfflineSavesAreNotOverwrittenByAutomaticSync() {
    val initial = CloudSlotHistory.Graph(listOf(original))
    assertEquals(CloudSlotHistory.Sync.UPLOAD, CloudSlotHistory.next(initial, left, base))
    val firstUpload = CloudSlotHistory.Graph(listOf(original, version(left, base)))
    assertEquals(CloudSlotHistory.Sync.CONFLICT, CloudSlotHistory.next(firstUpload, right, base))
    assertEquals(CloudSlotHistory.Sync.DOWNLOAD, CloudSlotHistory.next(firstUpload, base, base))
    assertEquals(CloudSlotHistory.Sync.DOWNLOAD, CloudSlotHistory.next(firstUpload, null, ""))
    assertEquals(CloudSlotHistory.Sync.IDLE, CloudSlotHistory.next(firstUpload, null, base))
  }

  @Test fun choosingARevisionJoinsBothBranchesAndStillAcceptsNewSaves() {
    val versions = listOf(original, version(left, base), version(right, base))
    val split = CloudSlotHistory.Graph(versions)
    assertEquals(setOf(left, right), split.headIds())
    assertNull(split.latest)
    val choice = resolve(right, split.headIds())
    val joined = CloudSlotHistory.Graph(versions, listOf(choice))
    assertEquals(choice, joined.latest)
    assertTrue(joined.hasState(left))
    assertEquals(CloudSlotHistory.Sync.DOWNLOAD, CloudSlotHistory.next(joined, left, left))
    assertEquals(CloudSlotHistory.Sync.ACKNOWLEDGE, CloudSlotHistory.next(joined, right, base))
    assertEquals(CloudSlotHistory.Sync.UPLOAD, CloudSlotHistory.next(joined, next, choice.id))
    val afterSave = CloudSlotHistory.Graph(versions + version(next, choice.id), listOf(choice))
    assertEquals(next, afterSave.latest?.state)
    assertEquals(CloudSlotHistory.Sync.DOWNLOAD, CloudSlotHistory.next(afterSave, right, choice.id))
  }

  @Test fun resolvingWithAnOlderCopyDoesNotCreateACycleAndLateBranchRemainsVisible() {
    val copies = listOf(original, version(left, base), version(right, base))
    val choice = resolve(base, setOf(left, right))
    val restored = CloudSlotHistory.Graph(copies, listOf(choice))
    assertEquals(base, restored.latest?.state)
    assertEquals(CloudSlotHistory.Sync.DOWNLOAD, CloudSlotHistory.next(restored, right, right))
    val raced = CloudSlotHistory.Graph(copies + version(next, right), listOf(choice))
    assertEquals(setOf(choice.id, next), raced.headIds())
    assertEquals(CloudSlotHistory.Sync.CONFLICT, CloudSlotHistory.next(raced, base, choice.id))
  }

  @Test fun concurrentDifferentChoicesRequireReviewAndIdenticalChoicesShareAnIdentity() {
    val copies = listOf(original, version(left, base), version(right, base))
    val choiceLeft = resolve(left, setOf(left, right))
    val choiceRight = resolve(right, setOf(right, left))
    assertEquals(choiceLeft, resolve(left, setOf(right, left)))
    val split = CloudSlotHistory.Graph(copies, listOf(choiceLeft, choiceRight))
    assertEquals(setOf(choiceLeft.id, choiceRight.id), split.headIds())
    assertEquals(CloudSlotHistory.Sync.CONFLICT, CloudSlotHistory.next(split, right, right))
  }

  @Test fun decisionMustMatchItsContentAndAnAvailableCopy() {
    val bytes = CloudSlotHistory.encode(game, right, setOf(left))
    val id = CloudSlotHistory.id(bytes)
    assertThrows(IllegalArgumentException::class.java) { CloudSlotHistory.decode("4541005B.1", id, bytes) }
    assertThrows(IllegalArgumentException::class.java) { CloudSlotHistory.decode(game, left, bytes) }
    val unavailable = CloudSlotHistory.Graph(listOf(original, version(left, base)), listOf(resolve(right, setOf(left))))
    assertNull(unavailable.latest)
    assertEquals(CloudSlotHistory.Sync.CONFLICT, CloudSlotHistory.next(unavailable, right, right))
  }

  @Test fun restoreReservesSlotOneAndOnlySelectsUnusedManualSlots() {
    assertEquals(2, CloudSlotHistory.freeManualSlot { false })
    assertEquals(4, CloudSlotHistory.freeManualSlot { it in 2..3 })
    assertNull(CloudSlotHistory.freeManualSlot { true })
  }
}
