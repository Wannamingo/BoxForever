package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePadProfilesTest {
  @Test fun changingAndDisablingKeepsMappingsUntilReset() {
    val first = PadProfile(mapOf(XInput.A to listOf(Binding.Key(96))), invertLY = true)
    val second = PadProfile(mapOf(XInput.A to listOf(Binding.Key(97))))
    val enabled = GamePadProfiles(enabled = true).save("u:first", first).save("u:second", second)
    val disabled = GamePadProfiles.fromStored(enabled.copy(enabled = false).encode())
    assertTrue(disabled.activeMappings().isEmpty())
    assertEquals(enabled, disabled.copy(enabled = true))
    val reset = disabled.reset("u:first").copy(enabled = true)
    assertEquals(mapOf("u:second" to second), reset.activeMappings())
    assertEquals(GamePadProfiles(), GamePadProfiles.fromStored(null))
  }

  @Test fun rejectsMalformedSettingsBackups() {
    assertNull(GamePadProfiles.parse("""{"enabled":true,"mappings":{"bad":{}}}"""))
    assertNull(GamePadProfiles.parse("""{"enabled":"false","mappings":{}}"""))
    assertTrue(SettingsBackupFormat.portableKey("per_game_settings", "4D530064.1/pad_profiles"))
  }
}
