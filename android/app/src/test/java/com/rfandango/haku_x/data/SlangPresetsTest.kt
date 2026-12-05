package com.rfandango.haku_x.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SlangPresetsTest {
  @get:Rule val folder = TemporaryFolder()

  private fun zip(vararg files: Pair<String, String>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { output ->
      for ((name, value) in files) {
        output.putNextEntry(ZipEntry(name))
        output.write(value.toByteArray())
        output.closeEntry()
      }
    }
    return bytes.toByteArray()
  }

  @Test fun resolvesPresetReferencesAndKeepsTexturePaths() {
    val store = SlangPresets(folder.newFolder())
    val archive = zip(
      "packs/vhs.slangp" to "#reference \"../base/base.slangp\"\nplay = art/play.png\n",
      "base/base.slangp" to "shaders = 1\nshader0 = pass.slang\ntextures = \"play\"\nplay = original.png\n",
      "base/pass.slang" to "#version 450\n#include \"../common/tape.inc\"\n",
      "base/original.png" to "original",
      "common/tape.inc" to "float sample;",
      "packs/art/play.png" to "override",
    )
    val result = store.importZip(archive.inputStream()).presets
    val vhs = result.single { it.label == "packs/vhs.slangp" }
    assertEquals("override", vhs.file.resolveSibling("art/play.png").readText())
    assertEquals(vhs, store.find(vhs.id))
    assertEquals(2, store.installed().size)
  }

  @Test fun rejectsAnEscapingEntryAndCleansUpStaging() {
    val path = folder.newFolder()
    val store = SlangPresets(path)
    assertThrows(IllegalArgumentException::class.java) {
      store.importZip(zip("../outside.slangp" to "bad").inputStream())
    }
    assertEquals(setOf(".import.lock"), path.list().orEmpty().toSet())
  }

  @Test fun rejectsNestedIncludesOutsideThePackageAndIgnoresBrokenSiblings() {
    val store = SlangPresets(folder.newFolder())
    val archive = zip(
      "valid.slangp" to "shaders = 1\nshader0 = valid.slang\n",
      "valid.slang" to "#version 450\n",
      "invalid.slangp" to "shaders = 1\nshader0 = sub/invalid.slang\n",
      "sub/invalid.slang" to "#version 450\n#include \"include.inc\"\n",
      "sub/include.inc" to "#pragma include_optional \"../../outside.inc\"\n",
    )
    val preset = store.importZip(archive.inputStream()).presets.single()
    assertEquals("valid.slangp", preset.label)
    assertNull(store.find(preset.id.substringBefore('/') + "/invalid.slangp"))
  }

  @Test fun repeatingAnImportKeepsTheSameIdAndStorage() {
    val directory = folder.newFolder()
    val store = SlangPresets(directory)
    val archive = zip("VHSPro.slangp" to "shaders = 1\nshader0 = pass.slang\n", "pass.slang" to "#version 450\n")
    val preset = store.importZip(archive.inputStream()).presets.single()
    repeat(5) { assertEquals(preset, store.importZip(archive.inputStream()).presets.single()) }
    assertEquals(listOf(preset), SlangPresets(directory).installed())
    assertEquals(1, directory.listFiles()!!.count { it.isDirectory })
  }

  @Test fun deleteAllClearsInstalledAndUnlistedFilesAndAllowsReimport() {
    val root = folder.newFolder()
    val store = SlangPresets(root)
    val source = folder.newFile("source.zip").apply {
      writeBytes(zip("vhs.slangp" to "shaders = 1\nshader0 = pass.slang\n", "pass.slang" to "#version 450\n"))
    }
    val first = source.inputStream().use(store::importZip).presets.single()
    val second = store.importZip(
      zip("other.slangp" to "shaders = 1\nshader0 = extra.slang\n", "extra.slang" to "#version 450\n").inputStream()
    ).presets.single()
    for (name in listOf(".interrupted", ".old.removed")) {
      root.resolve(name).apply { mkdir(); resolve("dependency.slang").writeText("leftover") }
    }
    val original = source.readBytes()
    assertThrows(IllegalStateException::class.java) {
      store.deleteAll { error("Could not clear selected presets") }
    }
    assertNotNull(store.find(first.id))
    var cleared = false
    store.deleteAll { cleared = true }
    assertTrue(cleared)
    assertTrue(store.installed().isEmpty())
    assertNull(store.find(first.id))
    assertNull(store.find(second.id))
    assertEquals(setOf(".lock", ".import.lock"), root.list().orEmpty().toSet())
    assertArrayEquals(original, source.readBytes())
    store.deleteAll {}
    val reimported = source.inputStream().use(store::importZip).presets.single()
    assertNotEquals(first.id, reimported.id)
    assertEquals(first.label, reimported.label)
  }

  @Test fun oldDuplicatesKeepTheirIdsAndCanBeDeletedWithoutRemovingSharedFiles() {
    val directory = folder.newFolder()
    val store = SlangPresets(directory)
    val archive = zip(
      "base.slangp" to "shaders = 1\nshader0 = pass.slang\n",
      "variant.slangp" to "#reference \"base.slangp\"\n",
      "pass.slang" to "#version 450\n",
    )
    val base = store.importZip(archive.inputStream()).presets.single { it.label == "base.slangp" }
    val original = base.file.parentFile!!
    original.resolve(".boxforever-fingerprints").delete()
    val olderId = "00000000-0000-0000-0000-000000000001"
    assertTrue(original.copyRecursively(directory.resolve(olderId)))
    val duplicate = "$olderId/base.slangp"

    assertEquals(2, store.installed().size)
    assertEquals(duplicate, store.installed(duplicate).single { it.label == "base.slangp" }.id)
    assertNotNull(store.find(base.id))
    assertEquals(setOf(base.id, duplicate), store.deletePreset(duplicate))
    assertNull(store.find(base.id))
    assertNull(store.find(duplicate))
    val remaining = store.installed().single()
    assertEquals("variant.slangp", remaining.label)
    SlangPackValidation(remaining.file.parentFile!!).check(remaining.file)
  }

  @Test fun sameNameWithDifferentDependenciesKeepsBothVariants() {
    val store = SlangPresets(folder.newFolder())
    for (version in 1..2) {
      val archive = zip("vhs.slangp" to "shaders = 1\nshader0 = pass.slang\n",
        "pass.slang" to "#version 450\n// revision $version\n")
      store.importZip(archive.inputStream())
    }
    assertEquals(2, store.installed().map { it.label }.distinct().size)
  }

  @Test fun copiesRelativeSiblingDependenciesOnlyInsideGrantedRoot() {
    val root = folder.newFolder()
    val preset = root.resolve("vhs/ntsc-vcr.slangp")
    preset.parentFile!!.mkdirs()
    preset.writeText("shaders = 2\nshader0 = ../ntsc/shaders/maister/pass.slang\nshader1 = ../misc/shaders/image-adjustment.slang\n")
    val requested = mutableListOf<String>()
    assertThrows(SlangPackValidation.OutsidePackage::class.java) {
      SlangPackValidation(preset.parentFile!!) { requested.add(it) }.check(preset)
    }
    assertTrue(requested.isEmpty())
    val dependencies = SlangPackValidation(root) {
      requested.add(it)
      root.resolve(it).apply { parentFile!!.mkdirs(); writeText("#version 450\n") }
    }.check(preset)
    assertEquals(listOf("ntsc/shaders/maister/pass.slang", "misc/shaders/image-adjustment.slang"), requested)
    assertEquals(3, dependencies.size)
  }
}
