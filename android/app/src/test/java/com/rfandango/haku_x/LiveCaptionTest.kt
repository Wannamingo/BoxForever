package com.rfandango.haku_x

import org.junit.Assert.*
import org.junit.Test

class LiveCaptionTest {
  @Test fun sentenceHits() {
    val c=SentenceReuse()
    c.put("Let’s go !","Поехали!")
    assertEquals("Поехали!",c["Let's  go!"])
    assertNull(c["Let's not go!"])
    assertNull(SentenceReuse()["Let's go!"])
    c.put("Gate 5","Ворота 5")
    assertNull(c["Gate 6"])
    assertNull(c["Gate 5?"])
  }
  @Test fun boundedEntries() {
    val c=SentenceReuse(2)
    c.put("a","1"); c.put("b","2")
    assertEquals("1",c["a"])
    c.put("c","3"); c.put("d","")
    assertNull(c["b"])
    assertNull(c["d"])
    assertEquals("1",c["a"])
  }
  @Test fun loadHysteresis() {
    val load=CaptionLoad()
    assertFalse(load.update(75f))
    assertTrue(load.update(89f))
    assertTrue(load.update(null))
    assertTrue(load.update(100f))
    assertTrue(load.update(99f))
    assertFalse(load.update(100f))
  }
  @Test fun limitedGrace() {
    assertEquals(900L,CaptionTiming.remaining(6,100))
    assertEquals(3000L,CaptionTiming.remaining(500,0))
    assertEquals(0L,CaptionTiming.remaining(500,3500))
  }
}
