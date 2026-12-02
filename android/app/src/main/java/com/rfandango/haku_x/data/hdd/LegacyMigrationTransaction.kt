package com.rfandango.haku_x.data.hdd

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** A pending journal is written before moving any data. Recovery can be interrupted and retried. */
internal class LegacyMigrationTransaction(private val files: File) {
  private val journal = File(files, ".legacy-migration.json")
  val staging = File(files, ".legacy-migration-staging")
  val pending get() = journal.isFile

  fun apply(workspace: File, moves: List<LegacyMigrationFiles.Move>, settingsBefore: String?,
    restoreSettings: (File) -> Unit, updateSettings: () -> Unit) {
    check(!pending)
    val original = File(workspace, "previous-settings.json")
    if (settingsBefore != null) write(original, settingsBefore)
    val record = JSONObject().put("workspace", workspace.relativeTo(staging).invariantSeparatorsPath)
      .put("settings", settingsBefore != null).put("moves", JSONArray(moves.map {
        JSONArray(listOf(relative(it.from), relative(it.to)))
      }))
    val temporary = File(workspace, "journal.json")
    write(temporary, record.toString())
    Files.move(temporary.toPath(), journal.toPath(), ATOMIC_MOVE)
    try {
      for ((from, to) in moves) move(from, to)
      updateSettings()
      Files.delete(journal.toPath())
    } catch (failure: Exception) {
      try { recover(restoreSettings) } catch (rollback: Exception) { failure.addSuppressed(rollback) }
      throw failure
    }
  }

  fun recover(restoreSettings: (File) -> Unit) {
    if (!pending) return
    val record = JSONObject(journal.readText())
    val name = record.getString("workspace")
    check(name.matches(Regex("(?:\\.restore-|settings-)[A-Za-z0-9-]+")))
    val workspace = File(staging, name)
    val moves = record.getJSONArray("moves")
    for (index in moves.length() - 1 downTo 0) {
      val pair = moves.getJSONArray(index)
      val from = target(pair.getString(0), workspace)
      val to = target(pair.getString(1), workspace)
      // A move either happened atomically or its source still exists. Reverse order also handles
      // destinations reused later in the transaction, such as the HDD directory itself.
      if (!from.exists()) move(to, from)
    }
    if (record.getBoolean("settings")) restoreSettings(File(workspace, "previous-settings.json"))
    Files.delete(journal.toPath())
  }

  private fun target(path: String, workspace: File): File {
    require(path.split('/').all { it.isNotEmpty() && it != ".." && it != "." && '\\' !in it })
    val diskPath = path == "native/hdd" || path.startsWith("native/hdd/") || path.startsWith("native/states/")
    require(diskPath || path.startsWith(relative(workspace) + "/"))
    return File(files, path)
  }

  private fun relative(file: File) = file.relativeTo(files).invariantSeparatorsPath

  private fun write(file: File, text: String) = file.outputStream().use {
    it.write(text.toByteArray(Charsets.UTF_8))
    it.fd.sync()
  }

  private fun move(from: File, to: File) {
    check(!to.exists()) { "A migration destination is already occupied" }
    check(to.parentFile!!.isDirectory || to.parentFile!!.mkdirs())
    Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
  }
}
