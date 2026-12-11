package com.rfandango.haku_x.data

import org.json.JSONObject

/** Per-game mappings keyed by the controller's persistent unit ID. */
internal data class GamePadProfiles(
  val enabled: Boolean = false,
  val mappings: Map<String, PadProfile> = emptyMap(),
) {
  fun activeMappings(): Map<String, PadProfile> = if (enabled) mappings else emptyMap()

  fun save(unit: String, profile: PadProfile) = copy(mappings = mappings + (unit to profile))

  fun reset(unit: String) = copy(mappings = mappings - unit)

  fun encode(): String = JSONObject()
    .put("enabled", enabled)
    .put("mappings", JSONObject().apply { mappings.forEach { (key, profile) -> put(key, profile.toJson()) } })
    .toString()

  companion object {
    fun parse(value: String?): GamePadProfiles? = value?.let { text ->
      runCatching {
        require(text.length <= 256 * 1024)
        val root = JSONObject(text)
        val enabled = root.get("enabled") as Boolean
        val entries = root.getJSONObject("mappings")
        val mappings = entries.keys().asSequence().associateWith { key ->
          require(key.startsWith("u:") && key.length in 3..512)
          PadProfile.fromJson(entries.getJSONObject(key))
        }
        GamePadProfiles(enabled, mappings)
      }.getOrNull()
    }

    fun fromStored(value: String?) = parse(value) ?: GamePadProfiles()
  }
}
