package com.rfandango.haku_x.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BoxForeverHostTest {
  private val key = "a".repeat(32)
  private val revision = "1".repeat(64)

  @Test fun normalizesPrivateHostAddress() {
    val host = NetworkFolder.parse(" HTTPS://PC.owner.ts.net:8443/boxforever/ ", NetworkFolderKind.HOST)!!
    assertEquals("https://pc.owner.ts.net:8443/boxforever", host.address.toString())
    assertEquals(host, NetworkFolder.parse("https://pc.owner.ts.net:8443", NetworkFolderKind.HOST))
    listOf("http://pc.owner.ts.net", "https://pc.owner.ts.net.example.org", "https://user@pc.owner.ts.net",
      "https://pc.owner.ts.net/other", "https://pc.owner.ts.net?token=secret").forEach {
      assertNull(NetworkFolder.parse(it, NetworkFolderKind.HOST))
    }
  }

  @Test fun acceptsOnlyVersionedOriginalXboxImageEntries() {
    fun manifest(game: String, protocol: Int = 1) = """{"version":$protocol,"games":[$game]}"""
    val game = """{"id":"$key","name":"Игра Xbox.xiso","size":73472,"version":"$revision"}"""
    val item = BoxForeverHost.parseCatalog(manifest(game)).single()
    assertEquals("$key.xiso", item.segment)
    assertEquals("Игра Xbox.xiso", item.name)
    assertThrows(NetworkImageProtocolError::class.java) { BoxForeverHost.parseCatalog(manifest("$game,$game")) }
    assertThrows(NetworkImageProtocolError::class.java) { BoxForeverHost.parseCatalog(manifest(game, 2)) }
    assertThrows(NetworkImageProtocolError::class.java) {
      BoxForeverHost.parseCatalog(manifest(game.replace("Игра Xbox.xiso", "../hidden.xiso")))
    }
  }
}
