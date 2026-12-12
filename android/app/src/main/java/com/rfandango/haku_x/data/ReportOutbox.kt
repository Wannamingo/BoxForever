package com.rfandango.haku_x.data

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Immutable confirmed payloads are shared by the launcher and native process. */
internal class ReportOutbox(private val root: File) {
  private fun <T> locked(block: () -> T): T = synchronized(LOCK) {
    check(root.isDirectory || root.mkdirs())
    RandomAccessFile(File(root, ".lock"), "rw").use { file -> file.channel.lock().use { block() } }
  }

  private fun write(file: File, value: String) {
    val temporary = File(root, file.name + ".tmp")
    FileOutputStream(temporary).use { it.write(value.toByteArray(Charsets.UTF_8)); it.fd.sync() }
    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
  }

  private fun snapshotFile(key: String): File {
    val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
    return File(root, "snapshot-$hash.json")
  }

  fun snapshot(key: String, payload: String) = locked { write(snapshotFile(key), payload) }
  fun snapshot(key: String): String? = locked { snapshotFile(key).takeIf(File::isFile)?.readText() }

  fun enqueue(payload: String): String = locked {
    require(payload.toByteArray(Charsets.UTF_8).size <= 16 * 1024)
    val id = JSONObject(payload).getString("report_id")
    require(ID.matches(id))
    val target = File(root, "report-$id.json")
    if (target.exists()) {
      check(JSONObject(target.readText()).getString("payload") == payload)
      return@locked id
    }
    check(records().count { it.optString("state") == "pending" } < 30)
    write(target, JSONObject().put("payload", payload).put("state", "pending").toString())
    records().filter { it.optString("state") != "pending" }.dropLast(50).forEach {
      val oldId = JSONObject(it.getString("payload")).getString("report_id")
      File(root, "report-$oldId.json").delete()
    }
    id
  }

  private fun records(): List<JSONObject> = root.listFiles { file ->
    file.isFile && file.name.startsWith("report-") && file.name.endsWith(".json")
  }.orEmpty().sortedBy { it.lastModified() }.map { JSONObject(it.readText()) }

  fun pending(): List<String> = locked {
    records().filter { it.optString("state") == "pending" }.map { it.getString("payload") }
  }

  fun finish(payload: String, receipt: String?) = locked {
    val id = JSONObject(payload).getString("report_id")
    require(ID.matches(id))
    val target = File(root, "report-$id.json")
    val record = JSONObject(target.readText())
    check(record.getString("payload") == payload)
    record.put("state", if (receipt == null) "rejected" else "sent")
    record.put("receipt", receipt)
    write(target, record.toString())
  }

  companion object {
    private val LOCK = Any()
    private val ID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
  }
}
