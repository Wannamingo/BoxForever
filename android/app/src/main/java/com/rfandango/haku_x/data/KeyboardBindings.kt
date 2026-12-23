package com.rfandango.haku_x.data

import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

internal data class VirtualPadButton(
  val binding: Binding?,
  val device: String? = null,
) {
  constructor(code: Int, device: String? = null) : this(Binding.Key(code), device)
}

internal class KeyboardBindings(context: Context) {
  // LauncherActivity edits this file and the separate native process reads it on resume.
  private val file = AtomicFile(File(context.filesDir, "keyboard-bindings.json"))

  fun load(): Map<Int, VirtualPadButton> = runCatching {
    val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
    json.keys().asSequence().mapNotNull { name ->
      val value = json.getJSONObject(name)
      val device = value.optString("device").ifEmpty { null }
      name.toIntOrNull()?.let { it to VirtualPadButton(Binding.decode(value.optString("binding")), device) }
    }.toMap()
  }.getOrDefault(emptyMap())

  fun save(bindings: Map<Int, VirtualPadButton>) {
    val output = file.startWrite()
    try {
      val json = JSONObject()
      bindings.forEach { (action, key) ->
        json.put(action.toString(), JSONObject().put("binding", key.binding?.encode()).put("device", key.device))
      }
      output.write(json.toString().toByteArray(Charsets.UTF_8))
      file.finishWrite(output)
    } catch (error: Exception) {
      file.failWrite(output)
      throw error
    }
  }
}
