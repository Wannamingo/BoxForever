package com.rfandango.haku_x.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoomInviteLinksTest {
  private val origin = "https://online-qa.example"
  private val token = "A".repeat(43)
  private val path = "/online/invite/$token"

  @Test fun acceptsExactHttpsOriginAndNormalizesDefaultPort() {
    assertEquals(token, RoomInviteLinks.token(origin + path, origin))
    assertEquals(token, RoomInviteLinks.token("https://ONLINE-QA.example:443$path", origin))
    assertEquals(token, RoomInviteLinks.token(origin + path, "$origin:443"))
  }

  @Test fun rejectsDifferentOriginsOrOtherPaths() {
    val links = listOf("http://online-qa.example$path", "https://online-qa.example:8443$path",
      "https://elsewhere.example$path", "https://online-qa.example.attacker.invalid$path",
      "https://somebody@online-qa.example$path", "$origin/other$path")
    links.forEach { assertNull(it, RoomInviteLinks.token(it, origin)) }
    assertNull(RoomInviteLinks.token(origin + path, ""))
  }

  @Test fun rejectsEncodedOrExtendedTokens() {
    listOf("$origin$path/", "$origin$path?extra=1", "$origin$path#section",
      "$origin$path%2F", "$origin/online/invite/%41${token.drop(1)}").forEach {
      assertNull(it, RoomInviteLinks.token(it, origin))
    }
  }

  @Test fun acceptsCustomSchemeOnlyOnTheIsolatedLoopbackBuild() {
    val local = "http://127.0.0.1:8787"
    val custom = "boxforever-online-qa://invite/$token"
    assertEquals(token, RoomInviteLinks.token(local + path, local))
    assertEquals(token, RoomInviteLinks.token(custom, local))
    assertNull(RoomInviteLinks.token(custom, origin))
    assertNull(RoomInviteLinks.token("boxforever-online-qa://elsewhere/$token", local))
    assertNull(RoomInviteLinks.token("http://127.0.0.1:8788$path", local))
  }
}
