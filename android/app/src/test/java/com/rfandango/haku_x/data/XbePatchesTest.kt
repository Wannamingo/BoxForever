package com.rfandango.haku_x.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XbePatchesTest {
  private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

  /**
   * An XBE of 0x10000 as base, headers of 0x1000 (each byte its position's low byte plus 0x55),
   * .text of 0x20 bytes at file 0x1000 loading at 0x11000 (0, 1, 2 ...), .data of 0x10 at file 0x1020
   * loading at 0x20000 (0xA0, 0xA1 ...); the sections' bytes follow each other in the file, not their
   * addresses.
   */
  private fun image(
    text: ByteArray = ByteArray(0x20) { it.toByte() },
    data: ByteArray = ByteArray(0x10) { (0xA0 + it).toByte() },
  ) = XbeImage(
    base = 0x10000,
    headers = ByteArray(0x1000) { (it + 0x55).toByte() },
    sections = listOf(XbeSection(0x20000, 0x1020, data), XbeSection(0x11000, 0x1000, text)),
  )

  private val image = image()

  private fun lines(r: XbeResolution) = (r as XbeResolution.Lines).lines
  private fun rejected(r: XbeResolution) = (r as? XbeResolution.Rejected)?.why

  @Test
  fun parsesOffsetLinesWithTheBytesTheyExpect() {
    val p = XbePatch.parse("offset 0x713B: D0 02 00 00 68 -> 90 90 90 90 90") as XbePatch.Offset
    assertEquals(0x713BL, p.offset)
    assertArrayEquals(bytes(0xD0, 0x02, 0x00, 0x00, 0x68), p.expected)
    assertArrayEquals(bytes(0x90, 0x90, 0x90, 0x90, 0x90), p.bytes)
    assertEquals(0x24AB08L, (XbePatch.parse("OFFSET 24ab08:d002->9090") as XbePatch.Offset).offset)
    assertEquals(0x1L, (XbePatch.parse("offset 0x1: 90 -> 91   # a comment") as XbePatch.Offset).offset)
  }

  @Test
  fun parsesSearchLines() {
    val p = XbePatch.parse("search DB44 85C9 -> DB44 9090") as XbePatch.Search
    assertArrayEquals(bytes(0xDB, 0x44, 0x85, 0xC9), p.find)
    assertArrayEquals(bytes(0xDB, 0x44, 0x90, 0x90), p.repl)
    assertNotNull(XbePatch.parse("search 8002->0005"))
  }

  @Test
  fun refusesLinesThatAreNotWellMade() {
    assertNull(XbePatch.parse("0x0011A2B4: 90 90"))          // an address line is the core's own
    assertNull(XbePatch.parse("find 8002 -> 0005"))           // the earlier find lines are gone
    assertNull(XbePatch.parse("search 8002 -> 000500"))       // not the same length
    assertNull(XbePatch.parse("search 80 0 -> 00 05"))        // half a byte
    assertNull(XbePatch.parse("search ?? 02 -> 00 05"))       // no wildcards
    assertNull(XbePatch.parse("offset 0x10:"))                // no bytes
    assertNull(XbePatch.parse("offset 0x10: 90"))             // no bytes it expects: it would patch any build
    assertNull(XbePatch.parse("offset 0x10: 90 ->"))          // no new bytes
    assertNull(XbePatch.parse("offset 0x10: 90 -> 91 92"))    // not the same length
    assertNull(XbePatch.parse("offset 0x123456789: 90 -> 91"))// more than 32 bits
    assertNull(XbePatch.parse("offset 0x10: " + "90".repeat(4097) + " -> " + "91".repeat(4097)))
  }

  @Test
  fun claimsEveryOffsetAndSearchLineWellMadeOrNot() {
    assertTrue(XbePatch.claims("offset 0x10: 90"))            // a bad one is the mod's problem, not the core's
    assertTrue(XbePatch.claims("  SEARCH 80 -> 00  # note"))
    assertTrue(XbePatch.claims("search"))
    assertFalse(XbePatch.claims("0x0011A2B4: 90 -> 91"))
    assertFalse(XbePatch.claims("offsets 1"))
    assertFalse(XbePatch.claims("# offset 0x10: 90 -> 91"))
  }

  @Test
  fun readsTheFileAcrossItsParts() {
    assertArrayEquals(bytes(0x55 + 0x24, 0x55 + 0x25), image.read(0x24, 2)!!)      // headers
    assertArrayEquals(bytes(4, 5, 6), image.read(0x1004, 3)!!)                     // .text
    assertArrayEquals(bytes(0x1E, 0x1F, 0xA0, 0xA1), image.read(0x101E, 4)!!)      // .text into .data
    assertArrayEquals(bytes((0xFFF + 0x55) and 0xFF, 0), image.read(0xFFF, 2)!!)   // headers into .text
    assertNull(image.read(0x1030, 1))                                            // past the last section
    assertNull(image.read(0x102F, 2))                                            // half of it out
    assertNull(image.read(-1, 1))
  }

  @Test
  fun offsetInTheHeadersGoesToTheBaseAddress() {
    val runs = image.addressRuns(0x124, bytes(0x01))!!
    assertEquals(1, runs.size)
    assertEquals(0x10124L, runs[0].first)
  }

  @Test
  fun offsetInASectionGoesToItsAddress() {
    val runs = image.addressRuns(0x1004, bytes(1, 2, 3))!!
    assertEquals(listOf(0x11004L), runs.map { it.first })
    val data = image.addressRuns(0x1028, bytes(1))!!
    assertEquals(0x20008L, data[0].first)
  }

  @Test
  fun offsetAcrossTwoSectionsIsCutWhereTheirAddressesJump() {
    // the last 2 bytes of .text and the first 2 of .data are neighbours in the file, not in memory
    val runs = image.addressRuns(0x101E, bytes(1, 2, 3, 4))!!
    assertEquals(listOf(0x1101EL, 0x20000L), runs.map { it.first })
    assertEquals(listOf(2, 2), runs.map { it.second.size })
  }

  @Test
  fun offsetAcrossTheHeadersAndTheFirstSectionIsCutAtTheHeadersEnd() {
    val runs = image.addressRuns(0xFFF, bytes(1, 2))!!
    assertEquals(listOf(0x10FFFL, 0x11000L), runs.map { it.first })
  }

  @Test
  fun offsetOutsideTheFileIsRefusedWhole() {
    assertNull(image.addressRuns(0x1030, bytes(1)))           // past the last section
    assertNull(image.addressRuns(0x102F, bytes(1, 2)))        // half of it out
  }

  @Test
  fun findAllListsThePlacesInFileOrderOverlappingOnesToo() {
    // .text comes first in the file though .data loads higher
    assertEquals(listOf(0x11005L), image.findAll(bytes(5, 6, 7), 2))
    assertEquals(listOf(0x20003L), image.findAll(bytes(0xA3, 0xA4), 2))
    assertTrue(image.findAll(bytes(0xFF, 0xFF), 2).isEmpty())
    assertTrue(image.findAll(ByteArray(0), 2).isEmpty())
    val zeros = image(text = ByteArray(5)) // 00 00 00 00 00: four places, as they overlap
    assertEquals(listOf(0x11000L, 0x11001L), zeros.findAll(bytes(0, 0), 2))
    assertEquals(4, zeros.findAll(bytes(0, 0), 10).size)
  }

  // ---- what a search line comes to

  @Test
  fun searchWritesOnlyTheBytesItChanges() {
    val p = XbePatch.parse("search 05 06 07 08 -> 05 FF 07 EE")!!
    assertEquals(listOf("0x00011006: 06 -> FF", "0x00011008: 08 -> EE"), lines(p.resolve(image)))
  }

  @Test
  fun searchThatIsInTwoPlacesOfOneSectionIsRejectedNotAppliedToTheFirst() {
    val text = ByteArray(0x20) { it.toByte() }
    text[0x10] = 0x05; text[0x11] = 0x06; text[0x12] = 0x07           // 05 06 07 again, after the one at 5
    val why = rejected(XbePatch.parse("search 05 06 07 -> 90 90 90")!!.resolve(image(text = text)))
    assertNotNull(why)
    assertTrue(why!!.contains("more than one place"))
  }

  @Test
  fun searchThatIsInTwoSectionsIsRejected() {
    val data = ByteArray(0x10) { (0xA0 + it).toByte() }
    data[0] = 0x05; data[1] = 0x06; data[2] = 0x07                    // the one in .text is at 5
    assertNotNull(rejected(XbePatch.parse("search 05 06 07 -> 90 90 90")!!.resolve(image(data = data))))
  }

  @Test
  fun searchThatOverlapsItselfIsRejected() {
    // 00 00 in 00 00 00: two places that share a byte
    val r = XbePatch.parse("search 00 00 -> 90 90")!!.resolve(image(text = ByteArray(3)))
    assertNotNull(rejected(r))
  }

  @Test
  fun searchThatIsInOnePlaceOfAnotherBuildOnlyStillFits() {
    // the same bytes made unique: what the author checked on the disc that he patched
    assertEquals(listOf("0x00011005: 05 -> 90"), lines(XbePatch.parse("search 04 05 06 -> 04 90 06")!!.resolve(image)))
  }

  @Test
  fun searchThatIsNotThereIsRejected() {
    assertTrue(rejected(XbePatch.parse("search FF FE -> 00 00")!!.resolve(image))!!.contains("no match"))
  }

  @Test
  fun searchThatChangesNothingFitsWithNothingToWrite() {
    assertTrue(lines(XbePatch.parse("search 05 06 07 -> 05 06 07")!!.resolve(image)).isEmpty())
  }

  // ---- what an offset line comes to

  @Test
  fun offsetWithTheBytesItExpectsIsCheckedAndWritten() {
    val p = XbePatch.parse("offset 0x1006: 06 07 08 -> FF 07 EE")!!
    assertEquals(listOf("0x00011006: 06 -> FF", "0x00011008: 08 -> EE"), lines(p.resolve(image)))
  }

  @Test
  fun offsetOfAnotherRevisionIsRejectedWhenTheBytesAreNotThose() {
    // in range, but another build has other code there
    val why = rejected(XbePatch.parse("offset 0x1006: 06 07 08 -> FF 07 EE")!!.resolve(image(text = ByteArray(0x20) { (it + 1).toByte() })))
    assertNotNull(why)
    assertTrue(why!!.contains("another build"))
    // one byte of three is not that of the author's disc
    assertNotNull(rejected(XbePatch.parse("offset 0x1006: 06 08 08 -> FF 07 EE")!!.resolve(image)))
  }

  @Test
  fun offsetInTheHeadersIsCheckedAgainstTheHeaders() {
    val p = XbePatch.parse("offset 0x124: 79 7A -> 00 01")!!                 // 0x124 + 0x55 = 0x179
    assertEquals(listOf("0x00010124: 79 7A -> 00 01"), lines(p.resolve(image)))      // two bytes that differ in a row are one line
    assertNotNull(rejected(XbePatch.parse("offset 0x124: 00 01 -> 79 7A")!!.resolve(image)))
  }

  @Test
  fun offsetAcrossTwoPartsChecksEveryPartAndIsRejectedIfOneDiffers() {
    val both = XbePatch.parse("offset 0x101E: 1E 1F A0 A1 -> 00 00 01 01")!!
    assertEquals(
      listOf("0x0001101E: 1E 1F -> 00 00", "0x00020000: A0 A1 -> 01 01"),
      lines(both.resolve(image)),
    )
    // the .data half is another build's
    assertNotNull(rejected(XbePatch.parse("offset 0x101E: 1E 1F B0 A1 -> 00 00 01 01")!!.resolve(image)))
  }

  @Test
  fun offsetOutsideTheFileIsRejected() {
    assertTrue(rejected(XbePatch.parse("offset 0x5000: 90 -> 91")!!.resolve(image))!!.contains("not in this XBE"))
    assertNotNull(rejected(XbePatch.parse("offset 0x102F: AF 00 -> 90 90")!!.resolve(image)))
  }

  @Test
  fun longRunsAreCutToShortManifestLines() {
    val big = XbeImage(0x10000, ByteArray(0x1000), listOf(XbeSection(0x11000, 0x1000, ByteArray(4096) { 1 })))
    val offset = lines(XbePatch.Offset(0x1000, ByteArray(300) { 1 }, ByteArray(300) { 7 }).resolve(big))
    assertEquals(5, offset.size)
    assertEquals("0x00011000: " + "01 ".repeat(63) + "01 -> " + "07 ".repeat(63) + "07", offset[0])
    // 200 ones are in many places of a section of ones: not an answer; give it one where they are in one
    val one = XbeImage(0x10000, ByteArray(0x1000), listOf(XbeSection(0x11000, 0x1000, ByteArray(4096) { if (it in 100 until 300) 1 else 0 })))
    val search = lines(XbePatch.Search(ByteArray(200) { 1 }, ByteArray(200) { 2 }).resolve(one))
    assertEquals(4, search.size)
    // the core reads a manifest line in 1023 characters, "patch<TAB>xbe<TAB>mod<TAB>" before it
    for (line in offset + search) assertTrue(line.length < 500)
    assertEquals(0x11000L + 100 + 64, search[1].substringBefore(':').removePrefix("0x").toLong(16))
  }

  // ---- a mod is left out whole

  private fun mod(id: String, vararg lines: Pair<String, String>) = ModInfo(id, id, "", "", lines.toList())

  @Test
  fun aModWithOneLineThatDoesNotFitIsLeftOutWholeAndTheOthersStay() {
    val good = "offset 0x1006: 06 07 08 -> FF 07 EE"
    val wrongRevision = "offset 0x1010: 00 00 -> 90 90"      // .text holds 10 11 there
    val ambiguous = "search 00 00 -> 90 90"                   // in more than one place of the zeros
    val mods = listOf(
      mod("fits", "default.xbe" to good, "default.xbe" to "0x00011000: 00 -> 01"),
      mod("wrong-revision", "default.xbe" to good, "default.xbe" to wrongRevision),   // the first line is fine, the second not
      mod("ambiguous", "default.xbe" to ambiguous),
      mod("addresses-only", "default.xbe" to "0x00011000: 00 -> 01"),
      mod("other-section", "\$u\\default.xbe" to good),
      mod("not-well-made", "default.xbe" to "offset 0x1006: 06"),
    )
    val usable = mods.filter { mod ->
      resolveManagedPatches(mod, if (mod.id == "ambiguous") image(text = ByteArray(0x20)) else image) != null
    }
    assertEquals(listOf("fits", "addresses-only"), usable.map { it.id })
  }

  @Test
  fun overlapRejectsTheWholeCheckedModAndKeepsTheLegacyMod() {
    val strict = mod("strict", "default.xbe" to "offset 0x1006: 06 07 -> FF EE")
    val legacy = mod("legacy", "DEFAULT.XBE" to "0x11007: 80")
    val unrelated = mod("unrelated", "default.xbe" to "offset 0x1010: 10 -> 90")
    val active = listOf(strict, legacy, unrelated)
    val managed = setOf(strict, unrelated)
    val checked = active.associateWith { it.takeIf(managed::contains)?.let { resolveManagedPatches(it, image) } ?: it.patches }
    val files = listOf(ModFile(strict, "Textures/HUD.bin", "test"))
    assertEquals(setOf(strict), conflictingManagedMods(managed, active, checked, files, emptyMap()))
  }

  @Test
  fun executableReplacementMakesCheckedPatchesIneligible() {
    val strict = mod("strict", "default.xbe" to "offset 0x1006: 06 -> FF")
    val replacement = mod("replacement")
    val patches = mapOf(strict to requireNotNull(resolveManagedPatches(strict, image)))
    val files = listOf(ModFile(replacement, "\\default.XBE", "test"))
    assertEquals(setOf(strict), conflictingManagedMods(setOf(strict), listOf(strict, replacement), patches, files, emptyMap()))
  }

  @Test
  fun losingAReplacementFileRejectsTheWholeCheckedMod() {
    val strict = mod("strict", "default.xbe" to "offset 0x1006: 06 -> FF")
    val other = mod("other")
    val patches = mapOf(strict to requireNotNull(resolveManagedPatches(strict, image)))
    val files = listOf(ModFile(strict, "textures/HUD.bin", "first"), ModFile(other, "textures\\hud.bin", "last"))
    val active = listOf(strict, other)
    assertEquals(setOf(strict), conflictingManagedMods(setOf(strict), active, patches, files, emptyMap()))
    assertTrue(conflictingManagedMods(setOf(strict), active, patches, files, mapOf("textures/hud.bin" to strict.id)).isEmpty())
  }
}
