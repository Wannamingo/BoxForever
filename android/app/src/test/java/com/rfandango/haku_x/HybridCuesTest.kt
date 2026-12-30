package com.rfandango.haku_x

import org.junit.Test
import org.junit.Assert.*

class HybridCuesTest {
  private val h=HybridCues()
  private val good="Look at this place Jack"
  private val weak="Look at this plxce Jack"

  @Test fun timingAndAgreementMatter() {
    assertEquals(weak,h.visual(weak,true,100))
    assertNull(h.speech("Look at this shark Jack",190))
    assertEquals(good,h.speech(good,300))
    assertEquals(good,h.visual(weak,true,800))
    assertEquals(weak,h.visual(weak,true,1600))
    assertNull(h.speech(good,3000))
  }

  @Test fun screenWinsWhenClear() {
    assertNull(h.speech(good,100))
    assertEquals(weak,h.visual(weak,false,250))
    assertNull(h.speech(good,300))
  }

  @Test fun silenceAndSceneChange() {
    assertEquals("",h.visual("",false,0))
    assertNull(h.speech(good,200))
    assertEquals(good,h.visual("",false,700))
    assertEquals("Listen!",h.speech("Listen!",900))
    assertEquals("",h.visual("",false,2500))
    h.reset()
    assertNull(h.speech("New scene",2650))
  }

  @Test fun keepNumbersAndDirections() {
    h.visual("We have 1234 hours",true,0)
    assertNull(h.speech("We have 1235 hours",100))
    h.visual("I said go west",true,200)
    assertNull(h.speech("I said go best",300))
  }
}
