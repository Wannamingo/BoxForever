package com.rfandango.haku_x.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JmpCatalogTest {
  private val rev = "a".repeat(40)
  private val path = "Artist/My Game {16x9} (NTSC) [A#+%].JMP"
  private val id = 0x4541007BL
  private val bytes = """#Jay's Magic Patcher
    |system=Xbox
    |game-title=My Game
    |region=NTSC
    |version=4541007B (EA-123) [00000007] {00112233} {44556677}
    |author=Artist
    |notes=FMV
    |#Screen
    |400:20""".trimMargin().toByteArray()

  private fun sha(data: ByteArray): String = MessageDigest.getInstance("SHA-1")
    .digest(("blob " + data.size + "\u0000").toByteArray() + data).joinToString("") { "%02x".format(it) }

  private fun tree(data: ByteArray = bytes, file: String = path, truncated: Boolean = false): String {
    val blob = JSONObject().put("path", file).put("type", "blob").put("mode", "100644")
      .put("size", data.size).put("sha", sha(data))
    return JSONObject().put("tree", JSONArray().put(blob)).put("sha", rev).put("truncated", truncated).toString()
  }

  private fun snapshot() = JmpIndex.rebuild(tree(), null, 1000) { _, _, emit -> emit(path, bytes) }

  @Test fun onlyExactTitleAndRelease() {
    val index = snapshot()
    assertTrue(index.forGame(id + 1).isEmpty())
    assertTrue(index.forGame(0).isEmpty())
    val target = index.forGame(id).single().details!!.target
    assertEquals(JmpPatch.Problem.REGION, target.mismatch(id, 7, 4, null))
    assertEquals(JmpPatch.Problem.TITLE, target.mismatch(id, 8, 1, null))
    assertEquals(JmpPatch.Problem.CRC, target.mismatch(id, 7, 1, 0))
    assertNull(target.mismatch(id, 7, 1, 0x44556677))
    assertNull(target.mismatch(id, 7, 1, 0x00112233))
    assertThrows(JmpPatch.Invalid::class.java) { JmpPatch.target("4541007B 4541007C", "PAL") }
  }

  @Test fun updateKeepsIdWithoutSharingBetweenDiscs() {
    val old = snapshot()
    val nextBytes = bytes + '\n'.code.toByte()
    val next = JmpIndex.rebuild(tree(nextBytes), old, 2000) { _, changed, emit ->
      assertEquals(setOf(path), changed.keys)
      emit(path, nextBytes)
    }
    val a = old.rows.single()
    val b = next.rows.single()
    assertNotEquals(a.blob, b.blob)
    assertEquals(a.modId("original"), b.modId("original"))
    assertNotEquals(a.modId("original"), b.modId("other"))
    assertTrue(UserModPack.isJmp("user:" + a.modId("original")))
    assertEquals(b.blob, ModCatalog.parseMod("id", "Name: test\nJmpBlob: " + b.blob).jmpBlob)
  }

  @Test fun noDownloadsForUnchangedTree() {
    val old = snapshot()
    val updated = JmpIndex.rebuild(tree(), old, 2000) { _, _, _ -> fail() }
    assertEquals(old.copy(checked = 2000), updated)
    assertTrue(updated.fresh(2100))
    assertFalse(updated.fresh(0))
    assertFalse(updated.fresh(2000 + 86400000))
  }

  @Test fun rejectsIncompleteOrUntrustedIndex() {
    for (input in listOf(tree(truncated = true), tree(file = "../x.JMP"), tree(), "{}")) {
      assertTrue(runCatching { JmpIndex.rebuild(input, null, 1) { _, _, _ -> } }.isFailure)
    }
    assertThrows(IllegalArgumentException::class.java) {
      JmpIndex.rebuild(tree(), null, 1) { _, _, emit -> emit(path, bytes + 0.toByte()) }
    }
  }

  @Test fun rejectsChangedContentBeforePreview() {
    val item = snapshot().rows.single()
    assertEquals(id, item.verified(bytes).titleId)
    assertThrows(IllegalArgumentException::class.java) { item.verified(bytes + 0.toByte()) }
    assertThrows(IllegalArgumentException::class.java) {
      item.copy(details = item.details!!.copy(region = "PAL")).verified(bytes)
    }
  }

  @Test fun pinnedAndEscapedAddress() {
    val address = JmpCatalog.address(rev, path)
    assertEquals("raw.githubusercontent.com", address.host)
    assertEquals(listOf(rev, "Artist", path.substringAfter('/')), address.pathSegments.takeLast(3))
    assertNull(address.fragment)
    assertNull(address.query)
  }

  @Test fun offlineFallbackAndCacheReplacement() {
    val folder = java.nio.file.Files.createTempDirectory("jmp-index").toFile()
    try {
      val file = File(folder, "local.json")
      val seed = snapshot()
      val repo = JmpCatalog(file) { seed.encode() }
      assertEquals(seed, repo.local())
      file.writeText("interrupted")
      assertEquals(seed, repo.local())
      repo.store(seed.copy(checked = 123))
      assertEquals(123L, repo.local().checked)
      assertEquals(listOf("local.json"), folder.list()!!.toList())
    } finally { folder.deleteRecursively() }
  }

  @Test fun bulkOnlyReadsSelectedEntries() {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      for (name in listOf("readme", path)) {
        zip.putNextEntry(ZipEntry("root/$name"))
        zip.write(bytes)
        zip.closeEntry()
      }
    }
    var count = 0
    JmpCatalog.archive(out.toByteArray(), setOf(path)) { name, content ->
      assertEquals(path, name)
      assertArrayEquals(bytes, content)
      count++
    }
    assertEquals(1, count)
  }

  @Test fun bundledCatalogRoundTrips() {
    val seed = JmpIndex.decode(File("src/main/assets/jmp-index.json").readText())
    assertEquals(seed, JmpIndex.decode(seed.encode()))
    assertTrue(seed.rows.size > 600)
    assertTrue(seed.forGame(id).any { it.details?.author == "Nemesis2000" })
  }
}
