package com.rfandango.haku_x.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CompatibilitySettingsTest {
  @Test fun portableProfilesPreserveAutoAndOldNumericMemory() {
    val auto = JSONObject().put("ram_mb", "auto").put("read_timing", "auto")
    assertTrue(SettingsProfileStore.decodeCore(auto, 2).isEmpty())
    assertEquals(mapOf(GameSetting.RAM_MB to "128"),
      SettingsProfileStore.decodeCore(JSONObject().put("ram_mb", 128), 1))
    for (mode in listOf("on", "off")) {
      val manual = JSONObject().put("ram_mb", "64").put("read_timing", mode)
      assertEquals(mapOf(GameSetting.RAM_MB to "64", GameSetting.READ_TIMING to mode),
        SettingsProfileStore.decodeCore(manual, 2))
    }
    for ((field, value) in listOf("ram_mb" to 64, "ram_mb" to "96", "ram_mb" to "+64",
      "read_timing" to false, "read_timing" to "true")) {
      assertThrows(IllegalArgumentException::class.java) {
        SettingsProfileStore.decodeCore(JSONObject().put(field, value), 2)
      }
    }
  }

  @Test fun unsupportedStoredValuesFallBackToAutoAndNativeStatusStaysUnknown() {
    assertEquals(ReadTimingMode.AUTO, ReadTimingMode.configured(null))
    assertEquals(ReadTimingMode.AUTO, ReadTimingMode.configured("corrupt"))
    assertNull(ReadTimingMode.AUTO.overrideValue)
    assertEquals(128, XboxMemory.configured("5553001D.1", "corrupt"))
    assertEquals(64, XboxMemory.configured("5553001D.1", "64"))
    assertNull(CompatibilityStatus.parse(null))
    assertNull(CompatibilityStatus.parse("96 console"))
    assertNull(CompatibilityStatus.parse("128 auto"))
    assertEquals(CompatibilityStatus(128, ReadTimingProfile.DVD_STREAMING),
      CompatibilityStatus.parse("128 dvd_streaming"))
  }
}
