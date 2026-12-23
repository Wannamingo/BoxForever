package com.rfandango.haku_x.online

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoomProfileTest {
  @Test fun legacyHaloProfileKeepsItsOriginalBuildRules() {
    val profile = RoomProfile.read(JSONObject().put("id", "halo2-usa-europe-base").put("revision", 1))
    assertEquals(RoomProfile.halo2, profile)
    assertFalse(profile.xboxLive)
    assertNull(profile.titleUpdate)
  }

  @Test fun liveProfileChoosesItsOwnRevisionAndUpdateInRoomRequests() {
    val digest = "1".repeat(64)
    val wire = JSONObject().put("id", "test-live-profile").put("revision", 2)
      .put("titleId", "12345678").put("title", "Test title").put("edition", "Test edition")
      .put("network", "xbox_live").put("build", JSONObject().put("titleId", "12345678")
        .put("xbeRevision", 3).put("xbeSha256", digest).put("titleUpdate", 4))
    val profile = RoomProfile.read(wire)
    assertTrue(profile.xboxLive)
    assertEquals(0x12345678L, profile.titleId)
    val request = RoomClient.build("12345678", 3, digest, emptyList(), profile, 4)
    assertEquals("test-live-profile", request.getString("profileId"))
    assertEquals(2, request.getInt("profileRevision"))
    assertEquals(4, request.getJSONObject("build").getInt("titleUpdate"))
  }
}
