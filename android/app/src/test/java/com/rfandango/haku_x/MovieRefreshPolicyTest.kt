package com.rfandango.haku_x

import org.junit.Assert.*
import org.junit.Test

class MovieRefreshPolicyTest {
  private val available = listOf(50f,60f,90f,100f,120f)
  @Test fun pal() {
    assertEquals(50f,MovieRefreshPolicy.choose(25f,60f,available))
    assertEquals(100f,MovieRefreshPolicy.choose(25f,120f,available))
    assertEquals(100f,MovieRefreshPolicy.choose(25f,100f,available))
  }
  @Test fun film() {
    assertEquals(120f,MovieRefreshPolicy.choose(24f,60f,available))
    assertEquals(119.88f,MovieRefreshPolicy.choose(23.976f,60f,listOf(60f,119.88f)))
    assertEquals(60f,MovieRefreshPolicy.choose(30f,60f,available))
  }
  @Test fun noExactMode() {
    assertEquals(60f,MovieRefreshPolicy.choose(25f,60f,listOf(60f)))
    assertEquals(90f,MovieRefreshPolicy.choose(25f,60f,listOf(60f,90f)))
    assertEquals(120f,MovieRefreshPolicy.choose(25f,60f,listOf(60f,120f)))
    assertNull(MovieRefreshPolicy.choose(0f,60f,available))
  }
}
