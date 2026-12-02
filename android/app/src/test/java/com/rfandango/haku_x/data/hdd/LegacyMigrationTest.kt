package com.rfandango.haku_x.data.hdd

import com.rfandango.haku_x.data.LegacyMigration
import com.rfandango.haku_x.data.SettingsBackupFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LegacyMigrationTest {
  @get:Rule val temp = TemporaryFolder()
  private val files get() = temp.root
  private val native get() = File(files, "native")
  private val transaction get() = LegacyMigrationTransaction(files)
  private val planner get() = LegacyMigrationFiles(native)
  private val game = "4541005B.2"

  private fun put(root: File, path: String, text: String) = File(root, path).apply {
    parentFile!!.mkdirs()
    writeText(text)
  }

  private fun slot(root: File, number: Int) = File(root, "states/$game/slot$number.hxs").apply {
    parentFile!!.mkdirs()
    // Minimal HXS v1 directory and one empty optional section. Payload validity is enforced by the core.
    writeBytes(ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
      .putInt(0x31535848).putInt(1).putInt(4).putInt(0x4541005B).putInt(1)
      .putInt(0x11223344).putInt(1).putLong(56).putLong(0).putInt(0).putInt(0).array())
  }

  private fun archive(source: File) = ByteArrayOutputStream().apply {
    Backup.write(this, source, states = true, caches = false) { _, _, _ -> }
  }.toByteArray()

  private fun prepare(bytes: ByteArray) = Backup.prepare(bytes.inputStream(), bytes.size.toLong(), transaction.staging,
    allowSaves = true) { _, _, _ -> }

  @Test fun oldFullBackupRestoresHddAndNativeSlotIntoCleanInstallation() {
    val source = temp.newFolder("old-package")
    put(source, "hdd/Partition1/UDATA/4541005b/driver/save.bin", "campaign")
    val original = slot(source, 1)
    put(source, "states/$game/slot1.properties", "name=Race\nprotected=true\n")
    val staged = prepare(archive(source))
    val plan = planner.preview(staged)
    assertFalse(plan.existingDisk)
    assertEquals(listOf(LegacyMigrationFiles.Slot(game, 1, 1)), plan.slots)
    transaction.apply(staged.workspace, plan.replace + plan.slotMoves, null, { error("no settings") }, {})
    assertEquals("campaign", File(native, "hdd/Partition1/UDATA/4541005b/driver/save.bin").readText())
    assertTrue(original.readBytes().contentEquals(File(native, "states/$game/slot1.hxs").readBytes()))
    assertTrue(File(native, "states/$game/slot1.properties").readText().contains("protected=true"))
    assertFalse(transaction.pending)
  }

  @Test fun collidingProtectedSlotMovesPastReservedSlotsAndPreservesExistingXboxSave() {
    val source = temp.newFolder("old-package")
    put(source, "hdd/Partition1/UDATA/4541005b/Profile/Payload.bin", "old campaign")
    put(source, "hdd/Partition1/UDATA/4541005b/Another/Payload.bin", "another campaign")
    slot(source, 1)
    slot(source, 2)
    put(source, "states/$game/slot1.jpg", "preview")
    val existing = put(native, "states/$game/slot1.hxs", "existing slot")
    val marker = put(native, "states/$game/slot1.properties", "protected=true")
    val save = put(native, "hdd/Partition1/UDATA/4541005B/profile/Payload.bin", "new campaign")
    val staged = prepare(archive(source))
    val plan = planner.preview(staged)
    assertEquals(listOf(LegacyMigrationFiles.Slot(game, 1, 3), LegacyMigrationFiles.Slot(game, 2, 2)), plan.slots)
    assertEquals(listOf("UDATA/4541005b/Profile"), plan.merge.conflicts)
    transaction.apply(staged.workspace, plan.merge.moves + plan.slotMoves, null, { error("no settings") }, {})
    assertEquals("existing slot", existing.readText())
    assertEquals("protected=true", marker.readText())
    assertEquals("new campaign", save.readText())
    assertEquals("another campaign", File(native, "hdd/Partition1/UDATA/4541005B/Another/Payload.bin").readText())
    assertEquals("preview", File(native, "states/$game/slot3.jpg").readText())
  }

  @Test fun whenManualSlotsAreFullTheImportSkipsTheCollision() {
    val source = temp.newFolder("old-package")
    put(source, "hdd/eeprom.bin", "old")
    slot(source, 1)
    for (number in 1..10) put(native, "states/$game/slot$number.hxs", "current $number")
    val preview = planner.preview(prepare(archive(source)))
    assertEquals(listOf(LegacyMigrationFiles.Slot(game, 1, null)), preview.slots)
    assertTrue(preview.slotMoves.isEmpty())
  }

  @Test fun retryingAnAlreadyInstalledSlotKeepsTheExistingCopy() {
    val source = temp.newFolder("old-package")
    put(source, "hdd/eeprom.bin", "old")
    val original = slot(source, 1)
    put(native, "states/$game/slot1.hxs", "previous local slot")
    original.copyTo(File(native, "states/$game/slot2.hxs"))
    val preview = planner.preview(prepare(archive(source)))
    assertEquals(listOf(LegacyMigrationFiles.Slot(game, 1, null, alreadyPresent = true)), preview.slots)
    assertTrue(preview.slotMoves.isEmpty())
  }

  @Test fun xboxSaveOnlyZipIsRecognizedAndDamagedZipLeavesExistingDataIntact() {
    val source = temp.newFolder("old-package")
    val entry = put(source, "4541005b/Race/save.bin", "old")
    val archive = ByteArrayOutputStream().apply {
      SaveArchive.write(this, listOf(SaveArchive.Pick(entry.parentFile!!.parentFile!!)))
    }.toByteArray()
    val current = put(native, "hdd/Partition1/UDATA/abcdeffe/Local/Payload.bin", "keep")
    assertThrows(IOException::class.java) { prepare(archive.copyOf(archive.size - 10)) }
    assertEquals("keep", current.readText())
    val prepared = prepare(archive)
    val plan = planner.preview(prepared)
    assertEquals("saves", prepared.info.kind)
    assertEquals(1, plan.merge.imports)
    assertTrue(plan.replace.isEmpty())
  }

  @Test fun interruptedDiskAndSettingsCanBeRecoveredOnNextStart() {
    val source = temp.newFolder("old-package")
    put(source, "hdd/Partition1/UDATA/4541005b/Race/save.bin", "incoming")
    slot(source, 1)
    val current = put(native, "hdd/Partition1/UDATA/abcdef01/Driver/save.bin", "previous")
    val cache = put(native, "hdd/Partition3/cached.bin", "retain")
    val prepared = prepare(archive(source))
    val plan = planner.preview(prepared)
    val settings = put(files, "actual-settings", "original")
    assertThrows(AssertionError::class.java) {
      transaction.apply(prepared.workspace, plan.replace + plan.slotMoves, settings.readText(), { error("simulated death") }) {
        settings.writeText("partly restored")
        throw AssertionError("process stopped")
      }
    }
    assertTrue(transaction.pending)
    assertEquals("retain", cache.readText())
    transaction.recover { settings.writeText(it.readText()) }
    assertEquals("original", settings.readText())
    assertEquals("previous", current.readText())
    assertEquals("retain", cache.readText())
    assertFalse(File(native, "states/$game/slot1.hxs").exists())
    assertFalse(transaction.pending)
  }

  @Test fun creatingANewSlotDuringInstallRollsBackEarlierMoves() {
    val workspace = File(transaction.staging, "settings-test").apply { mkdirs() }
    val source = put(workspace, "a", "incoming")
    val another = put(workspace, "b", "incoming duplicate")
    val target = File(native, "states/$game/slot1.hxs")
    val occupied = put(native, "states/$game/slot2.hxs", "existing")
    val moves = listOf(LegacyMigrationFiles.Move(source, target), LegacyMigrationFiles.Move(another, occupied))
    assertThrows(IllegalStateException::class.java) { transaction.apply(workspace, moves, null, {}, {}) }
    assertEquals("existing", occupied.readText())
    assertEquals("incoming", source.readText())
    assertFalse(target.exists())
    assertFalse(transaction.pending)
  }

  @Test fun settingsFromV2KeepAbsentNewOptionsAndUpdateTheOldGameProfile() {
    fun snapshot(app: Map<String, Any>, gameSetting: String) = SettingsBackupFormat.Snapshot(
      mapOf("x1box_prefs" to app, "per_game_settings" to mapOf("$game/fps_limit" to gameSetting), "library_ui" to emptyMap()),
      SettingsBackupFormat.files.associateWith { null }, "system", 1795590000000L)
    val current = snapshot(mapOf("replay_duration" to 180), "60")
    val old = snapshot(mapOf("render_scale" to 2), "30")
    val json = SettingsBackupFormat.encode(old)
    assertThrows(IllegalArgumentException::class.java) { SettingsBackupFormat.decode(json.dropLast(2)) }
    val decoded = SettingsBackupFormat.decode(json)
    val merged = LegacyMigration.mergeSettings(current, decoded)
    assertEquals(mapOf("replay_duration" to 180, "render_scale" to 2), merged.preferences["x1box_prefs"])
    assertEquals("30", merged.preferences.getValue("per_game_settings")["$game/fps_limit"])
    assertEquals(1, LegacyMigration.conflicts(current, decoded))
  }
}
