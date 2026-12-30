package com.rfandango.haku_x.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class JmpPatchTest {
  private val id = 0x12345678L
  private val image = ByteArray(0x410).also {
    ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(0, 0x48454258)
      putInt(0x104, 0x10000)
      putInt(0x108, 0x400)
      putInt(0x118, 0x10180)
      putInt(0x188, id.toInt())
      putInt(0x220, 1)
      putInt(0x22c, 5)
      putInt(0x11c, 1)
      putInt(0x120, 0x10300)
      putInt(0x30c, 0x400)
      putInt(0x310, 16)
      putInt(0x400, 0x11223344)
      putInt(0x404, 0x11223344)
    }
  }
  private val crc = "%08X".format(CRC32().apply { update(image) }.value)
  private fun doc(body: String, region: String = "NTSC+JPN", version: String = "12345678 (AB-001) {$crc}") =
    ("\uFEFF#Jay's Magic Patcher (www.jayxbox.com)\r\nsystem=Xbox\r\ngame-title=QA\r\n" +
      "region=$region\r\nversion=$version\r\nauthor=Demo\r\nnotes=a=b<br>ok\r\n$body\r\n").toByteArray()
  private fun run(body: String, limit: Int = 2048): ByteArray {
    val p = JmpPatch.parse(doc(body))
    return p.patched(image, p.defaults, limit, id, 5, 1)
  }
  private fun rejects(problem: JmpPatch.Problem, action: () -> Unit) {
    val error = assertThrows(JmpPatch.Invalid::class.java) { action() }
    assertEquals(problem, error.problem)
  }

  @Test fun recognizesHeaderWithBomAndBlankFields() {
    val raw = doc("#Edit\n400:00", "", "")
    assertEquals(GamePatchFormat.JMP, GamePatchFormat.detect(raw.copyOf(48)))
    val p = JmpPatch.parse(raw)
    assertTrue(p.needsConfirmation)
    assertEquals("a=b ok", p.notes)
    assertEquals("Demo", p.author)
    assertNull(p.titleId)
    assertNull(p.crc)
  }

  @Test fun exactReleaseAndCrc() {
    val p = JmpPatch.parse(doc("#Edit\n0x400:01"))
    assertFalse(p.needsConfirmation)
    assertEquals(crc.toLong(16), p.checkSource(image, id, 5, 1))
    rejects(JmpPatch.Problem.TITLE) { p.checkSource(image, 0x1000, 5, 1) }
    rejects(JmpPatch.Problem.TITLE) { p.checkSource(image, id, 6, 1) }
    rejects(JmpPatch.Problem.CRC) { p.checkSource(image.copyOf().also { it[1024] = 0 }, id, 5, 1) }
    rejects(JmpPatch.Problem.REGION) { JmpPatch.parse(doc("#x\n400:00", "PAL")).checkSource(image, id, 5, 1) }
  }

  @Test fun orderedFirstMatchAndDefaultOff() {
    val p = JmpPatch.parse(doc("#First\n44 33 22 11\n00112233\n#Byte\n0X00000401:FF\n#Optional [-]\n404:00"))
    assertEquals(setOf(0, 1), p.defaults)
    val out = p.patched(image, p.defaults, 2048, id, 5, 1)
    assertArrayEquals(byteArrayOf(0, -1, 0x22, 0x33, 0x44), out.copyOfRange(0x400, 0x405))
    assertEquals(0x44, image[0x400].toInt())
    assertEquals(0, p.patched(image, setOf(2), 2048, id, 5, 1)[0x404].toInt())
  }

  @Test fun appendAndSearchRespectCurrentEnd() {
    val out = run("#Grow\nAPPEND:FEED\n#Find\nFEED\nBEEF\n#Byte\n411:CA")
    assertArrayEquals(byteArrayOf(0xbe.toByte(), 0xca.toByte()), out.takeLast(2).toByteArray())
    rejects(JmpPatch.Problem.RANGE) { run("#First\n410:01\n#Late\nAPPEND:FE") }
    rejects(JmpPatch.Problem.LIMIT) { run("#Grow\nAPPEND:AA", image.size) }
  }

  @Test fun failedRecordLeavesSourceIntact() {
    val before = image.copyOf()
    rejects(JmpPatch.Problem.MATCH) { run("#First\n400:00\n#Missing\nDEADC0DE\n00000000") }
    assertArrayEquals(before, image)
    rejects(JmpPatch.Problem.RANGE) { run("#Offset\n0xFFFFFFFF:AF") }
    rejects(JmpPatch.Problem.IMAGE) { run("#Bad\n310:FFFFFF7F") }
    rejects(JmpPatch.Problem.IMAGE) { run("#Bad\n0:00") }
    rejects(JmpPatch.Problem.TITLE) { run("#Changed\n188:00") }
  }

  @Test fun refusesMalformedOrEmptyUpdates() {
    for (s in listOf("#x\n400:0", "#x\n400:GG", "#x\nAA\nBBBB", "#x\nAA", "400:FF", "#x\nAPPEND:", "#x\n-1:FF")) {
      rejects(JmpPatch.Problem.FORMAT) { run(s) }
    }
    rejects(JmpPatch.Problem.EMPTY) { run("#Off [-]\n400:00") }
    rejects(JmpPatch.Problem.EMPTY) { run("#Same\n400:44") }
    rejects(JmpPatch.Problem.FORMAT) { JmpPatch.parse(doc("#x\n400:FF", version = "{123}")) }
    rejects(JmpPatch.Problem.LIMIT) { JmpPatch.parse(ByteArray(JmpPatch.MAX_PATCH + 1)) }
  }

  @Test fun removeOneLeavesOtherPacksAlone() {
    val root = java.nio.file.Files.createTempDirectory("jmp-test").toFile()
    try {
      val key = "12345678.5"
      val dir = java.io.File(root, key)
      val name = "jmp-" + "0".repeat(32)
      val pack = java.io.File(dir, name)
      java.io.File(pack, "files").mkdirs()
      java.io.File(pack, "mod.txt").writeText("Name: JMP")
      java.io.File(pack, "files/default.xbe").writeBytes(image)
      val other = java.io.File(dir, "cheats.txt").apply { writeText("keep") }
      assertThrows(IllegalArgumentException::class.java) { UserModPack.removeJmp(root, key, "user:../bad") }
      UserModPack.removeJmp(root, key, "user:$name")
      assertFalse(pack.exists())
      assertEquals("keep", other.readText())
    } finally { root.deleteRecursively() }
  }
}
