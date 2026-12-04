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
    val result = store.importZip(archive.inputStream())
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
    assertTrue(path.list().orEmpty().isEmpty())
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
    val preset = store.importZip(archive.inputStream()).single()
    assertEquals("valid.slangp", preset.label)
    assertNull(store.find(preset.id.substringBefore('/') + "/invalid.slangp"))
  }
}
