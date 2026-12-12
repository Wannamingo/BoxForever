package com.rfandango.haku_x.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.util.Base64

class CompatibilityWebReportTest {
  @Test fun liveGameUsesAFragmentWithTechnicalDataAndAnEmptyAssessment() {
    val destination = URI("https://example.test/compatibility/")
    val draft = CompatibilityWebReport.Draft("Принц & Co", "5553001D.42753", "3.2.1 (65)",
      "RG476H", "14", 128, "console", "emulator_state")
    val opened = URI(CompatibilityWebReport.url(destination, draft))
    assertNull(opened.rawQuery)
    val decoded = JSONObject(String(Base64.getUrlDecoder().decode(opened.rawFragment.substringAfter("submit=")), Charsets.UTF_8))
    assertEquals("Принц & Co", decoded.getString("game_name"))
    assertEquals("5553001D", decoded.getString("title_id"))
    assertEquals("42753", decoded.getString("xbe_revision"))
    assertEquals(128, decoded.getInt("ram_mb"))
    assertEquals("console", decoded.getString("read_profile"))
    assertFalse(decoded.has("scenario"))
    assertFalse(decoded.has("finding"))
  }

  @Test fun cardDraftDoesNotGuessARunOrIncludeFallbackFilePaths() {
    val draft = CompatibilityWebReport.Draft("Example", "path:library/private/folder")
    val opened = URI(CompatibilityWebReport.url(URI("https://example.test/"), draft))
    val text = String(Base64.getUrlDecoder().decode(opened.rawFragment.substringAfter("submit=")), Charsets.UTF_8)
    assertFalse(text.contains("private"))
    val decoded = JSONObject(text)
    assertFalse(decoded.has("version"))
    assertFalse(decoded.has("device"))
    assertFalse(decoded.has("title_id"))
  }

  @Test fun onlyHttpsOrDebugLoopbackCanOpenTheCatalog() {
    assertNotNull(CompatibilityWebReport.catalogUri("https://example.test/BoxForever-Compatibility/", false))
    assertNotNull(CompatibilityWebReport.catalogUri("http://127.0.0.1:8767/", true))
    assertNull(CompatibilityWebReport.catalogUri("http://127.0.0.1:8767/", false))
    assertNull(CompatibilityWebReport.catalogUri("http://example.test/", true))
    assertNull(CompatibilityWebReport.catalogUri("https://example.test/?token=key", false))
    assertNull(CompatibilityWebReport.catalogUri("https://example.test/#x", false))
    assertNull(CompatibilityWebReport.catalogUri("file:///data/local/index.html", true))
  }
}
