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
    decode(file.readFully().toString(Charsets.UTF_8)).orEmpty()
  }.getOrDefault(emptyMap())

  fun save(bindings: Map<Int, VirtualPadButton>) {
    val output = file.startWrite()
    try {
      output.write(encode(bindings).toByteArray(Charsets.UTF_8))
      file.finishWrite(output)
    } catch (error: Exception) {
      file.failWrite(output)
      throw error
    }
  }

  companion object {
    fun encode(bindings: Map<Int, VirtualPadButton>): String = JSONObject().apply {
      bindings.forEach { (action, key) ->
        put(action.toString(), JSONObject().put("binding", key.binding?.encode()).put("device", key.device))
      }
    }.toString()

    fun decode(raw: String?): Map<Int, VirtualPadButton>? = raw?.let { text ->
      runCatching {
        val json = JSONObject(text)
        json.keys().asSequence().mapNotNull { name ->
          val action = name.toIntOrNull() ?: return@mapNotNull null
          val value = json.getJSONObject(name)
          val code = value.optString("binding").ifEmpty { null }
          val binding = code?.let { requireNotNull(Binding.decode(it)) }
          action to VirtualPadButton(binding, value.optString("device").ifEmpty { null })
        }.toMap()
      }.getOrNull()
    }
  }
}
