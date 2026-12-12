package com.rfandango.haku_x.data

internal enum class ReadTimingMode(val id: String) {
  AUTO("auto"), ON("on"), OFF("off");

  val overrideValue get() = id.takeUnless { this == AUTO }

  companion object {
    fun parse(value: String?) = entries.firstOrNull { it.id == value }
    fun configured(value: String?) = parse(value) ?: AUTO
  }
}

internal enum class ReadTimingProfile(val id: String) {
  NONE("none"), CONSOLE("console"), DVD_STREAMING("dvd_streaming");

  companion object {
    fun parse(value: String?) = entries.firstOrNull { it.id == value }
  }
}

internal data class CompatibilityStatus(val ramMb: Int, val readProfile: ReadTimingProfile) {
  companion object {
    fun parse(value: String?): CompatibilityStatus? {
      val fields = value?.split(' ') ?: return null
      val ram = XboxMemory.parse(fields.firstOrNull()) ?: return null
      val profile = ReadTimingProfile.parse(fields.getOrNull(1)) ?: return null
      return CompatibilityStatus(ram, profile)
    }
  }
}
