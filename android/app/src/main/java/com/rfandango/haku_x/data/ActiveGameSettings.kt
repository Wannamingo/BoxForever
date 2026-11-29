package com.rfandango.haku_x.data

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Captured launch arguments are published only after the core displays a frame. */
internal class ActiveGameSettings(context: Context) {
  private val app = context.applicationContext
  private val data = AtomicFile(File(app.filesDir, "performance/current-settings.json"))

  data class Session(
    val values: Map<String, String>,
    val driver: String?,
    val automatic: Boolean,
  )

  fun publish(game: String, session: Session) {
    val json = JSONObject().put("game", game).put("pid", Process.myPid())
      .put("values", JSONObject(session.values)).put("automatic", session.automatic)
      .put("driver", session.driver ?: JSONObject.NULL)
    data.baseFile.parentFile?.mkdirs()
    val stream = data.startWrite()
    try {
      stream.write(json.toString().toByteArray(Charsets.UTF_8))
      data.finishWrite(stream)
    } catch (error: Exception) {
      data.failWrite(stream)
      throw error
    }
  }

  fun read(game: String): Session? = runCatching {
    val json = readJson()
    if (json.getString("game") != game || !pidAlive(json.getInt("pid"))) return@runCatching null
    val values = json.getJSONObject("values")
    Session(values.keys().asSequence().associateWith { values.getString(it) },
      json.optString("driver").takeUnless { json.isNull("driver") }, json.getBoolean("automatic"))
  }.getOrNull()

  fun clear() {
    runCatching { if (readJson().getInt("pid") == Process.myPid()) data.delete() }
  }

  private fun readJson() = JSONObject(data.readFully().toString(Charsets.UTF_8))

  private fun pidAlive(pid: Int): Boolean =
    app.getSystemService(ActivityManager::class.java)?.runningAppProcesses?.any {
      it.pid == pid && it.processName == app.packageName + ":native"
    } == true
}
