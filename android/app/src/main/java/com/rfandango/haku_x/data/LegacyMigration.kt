package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.rfandango.haku_x.data.hdd.Backup
import com.rfandango.haku_x.data.hdd.LegacyMigrationFiles
import com.rfandango.haku_x.data.hdd.LegacyMigrationTransaction
import com.rfandango.haku_x.data.hdd.XboxHdd
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

internal class LegacyMigration(private val context: Context) {
  enum class DiskMode { MERGE, REPLACE, SKIP }
  data class Archive(val name: String, val prepared: Backup.Prepared, val preview: LegacyMigrationFiles.Preview)
  data class Settings(val name: String, val snapshot: SettingsBackupFormat.Snapshot, val conflicts: Int)
  data class Result(val slots: Int, val settings: Boolean, val safetyCopy: String?, val hddRestored: Boolean, val mergedFolders: Int)
  class GameRunning : IOException()
  class PreviewChanged : IOException()
  class SafetyCopyFailed(cause: Exception) : IOException(cause)

  private val resolver = context.contentResolver
  private val store = SettingsBackupStore(context)
  private val transaction = LegacyMigrationTransaction(context.filesDir)
  private val states = SaveStateStore.root(context)
  private val native = states.parentFile!!
  private val files = LegacyMigrationFiles(native)

  fun gameRunning(): Boolean = store.gameRunning()

  fun readArchive(uri: Uri, progress: XboxHdd.Progress): Archive {
    val (name, size) = documentInfo(uri)
    val prepared = checkNotNull(resolver.openInputStream(uri)).use {
      Backup.prepare(it, size, transaction.staging, allowSaves = true, progress)
    }
    try {
      return Archive(name, prepared, SaveStateStore.locked(states) { files.preview(prepared) })
    } catch (error: Exception) {
      prepared.discard()
      throw error
    }
  }

  fun refresh(archive: Archive): Archive = SaveStateStore.locked(states) {
    archive.copy(preview = files.preview(archive.prepared))
  }

  fun readSettings(uri: Uri): Settings {
    val source = checkNotNull(resolver.openInputStream(uri)).use(SettingsBackupFormat::read)
    return Settings(documentInfo(uri).first, source, conflicts(currentSettings(), source))
  }

  fun refresh(settings: Settings): Settings = settings.copy(conflicts = conflicts(currentSettings(), settings.snapshot))

  fun apply(archive: Archive?, settings: Settings?, disk: DiskMode, importSlots: Boolean,
    backupFolder: Uri?, progress: XboxHdd.Progress): Result = SaveStateStore.locked(states) {
    if (gameRunning()) throw GameRunning()
    recoverLocked()
    val preview = archive?.let {
      files.preview(it.prepared).also { updated -> if (updated != it.preview) throw PreviewChanged() }
    }
    val diskMoves = when (disk) {
      DiskMode.MERGE -> preview?.merge?.moves.orEmpty()
      DiskMode.REPLACE -> preview?.replace.orEmpty()
      DiskMode.SKIP -> emptyList()
    }
    val slotMoves = if (importSlots) preview?.slotMoves.orEmpty() else emptyList()
    check(diskMoves.isNotEmpty() || slotMoves.isNotEmpty() || settings != null)
    val settingsBefore = if (settings != null || backupFolder != null) store.export() else null
    val merged = settings?.let {
      val current = SettingsBackupFormat.decode(checkNotNull(settingsBefore))
      if (conflicts(current, it.snapshot) != it.conflicts) throw PreviewChanged()
      mergeSettings(current, it.snapshot)
    }
    val safetyCopy = backupFolder?.let { folder ->
      try { writeSafetyCopy(folder, checkNotNull(settingsBefore), progress) }
      catch (error: Exception) { throw SafetyCopyFailed(error) }
    }
    if (gameRunning()) throw GameRunning()
    val workspace = archive?.prepared?.workspace ?: run {
      transaction.staging.mkdirs()
      Files.createTempDirectory(transaction.staging.toPath(), "settings-").toFile()
    }
    try {
      transaction.apply(workspace, diskMoves + slotMoves, settingsBefore.takeIf { merged != null }, ::restoreSettings) {
        if (merged != null) store.restore(merged)
      }
    } finally {
      if (archive == null && !transaction.pending) workspace.deleteRecursively()
    }
    Result(if (importSlots) preview?.imports ?: 0 else 0, merged != null, safetyCopy,
      disk == DiskMode.REPLACE && diskMoves.isNotEmpty(), if (disk == DiskMode.MERGE) preview?.merge?.imports ?: 0 else 0)
  }

  fun discard(archive: Archive) = SaveStateStore.locked(states) {
    if (!transaction.pending) archive.prepared.discard()
  }

  fun recoverAtStart() {
    if (!transaction.pending) return
    SaveStateStore.locked(states) { recoverLocked() }
  }

  private fun recoverLocked() {
    if (!transaction.pending) return
    if (gameRunning()) throw GameRunning()
    transaction.recover(::restoreSettings)
  }

  private fun restoreSettings(document: File) = store.restore(document.inputStream().use(SettingsBackupFormat::read))

  private fun writeSafetyCopy(uri: Uri, settings: String, progress: XboxHdd.Progress): String {
    val parent = checkNotNull(DocumentFile.fromTreeUri(context, uri))
    val date = SimpleDateFormat("yyyy-MM-dd-HHmmss", Locale.ROOT).format(Date())
    val name = "BoxForever-before-transfer-$date-${UUID.randomUUID().toString().take(8)}"
    val folder = checkNotNull(parent.createDirectory(name))
    try {
      val config = checkNotNull(folder.createFile("application/json", "BoxForever-settings.json"))
      checkNotNull(resolver.openOutputStream(config.uri, "wt")).bufferedWriter(Charsets.UTF_8).use { it.write(settings) }
      if (listOf(File(native, "hdd"), states).any { it.walkTopDown().any(File::isFile) }) {
        val archive = checkNotNull(folder.createFile("application/zip", "BoxForever-Xbox-HDD.zip"))
        checkNotNull(resolver.openOutputStream(archive.uri, "wt")).use {
          Backup.write(it, native, states = true, caches = true, progress)
        }
      }
      return folder.name ?: name
    } catch (error: Exception) {
      runCatching { folder.delete() }
      throw error
    }
  }

  private fun documentInfo(uri: Uri): Pair<String, Long> = resolver.query(uri,
    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
    if (!cursor.moveToFirst()) return@use null
    val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
    val size = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let(cursor::getLong) ?: 0
    name.orEmpty() to size
  } ?: ("" to 0L)

  private fun currentSettings() = SettingsBackupFormat.decode(store.export())

  companion object {
    fun pending(context: Context) = LegacyMigrationTransaction(context.filesDir).pending

    fun resumeAfterProcessExit(context: Context) {
      val transaction = LegacyMigrationTransaction(context.filesDir)
      if (transaction.pending) LegacyMigration(context).recoverAtStart()
      val orphans = transaction.staging.listFiles().orEmpty().filter { it.isDirectory &&
        (it.name.startsWith(".restore-") || it.name.startsWith("settings-")) }
      if (orphans.isNotEmpty()) Thread({ orphans.forEach { it.deleteRecursively() } }, "migration-cleanup").start()
    }

    internal fun mergeSettings(current: SettingsBackupFormat.Snapshot, incoming: SettingsBackupFormat.Snapshot) =
      incoming.copy(
        preferences = current.preferences.mapValues { (name, values) -> values + incoming.preferences.getValue(name) },
        documents = current.documents + incoming.documents.filterValues { it != null },
        performance = current.performance + incoming.performance,
      )

    internal fun conflicts(current: SettingsBackupFormat.Snapshot, incoming: SettingsBackupFormat.Snapshot): Int =
      incoming.preferences.entries.sumOf { (name, values) ->
        values.count { (key, value) -> current.preferences.getValue(name)[key]?.let { it != value } == true }
      } + incoming.documents.count { (name, value) -> value != null && current.documents[name]?.let { it != value } == true } +
        incoming.performance.count { (name, value) -> current.performance[name]?.let { it != value } == true } +
        (if (current.language != incoming.language) 1 else 0)
  }
}
