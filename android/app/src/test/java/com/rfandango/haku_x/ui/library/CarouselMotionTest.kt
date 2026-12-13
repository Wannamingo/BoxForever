package com.rfandango.haku_x.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CarouselMotionTest {
  @Test fun promoCadence() {
    assertEquals(165, carouselDuration(false, false))
    assertEquals(190, carouselDuration(true, false))
    assertEquals(110, carouselDuration(false, true))
    assertEquals(110, carouselDuration(true, true))
  }

  @Test fun flatCarouselIsSymmetricAndCasesDoNotOverlap() {
    fun pose(d: Float) = carouselPose(d, 1280f, 400f, false, 0f)
    assertEquals(640f, pose(0f).center, .001f)
    for (n in -200..200) {
      val d = n / 100f
      val a = pose(d)
      val b = pose(d + 1)
      assertEquals(1280f, a.center + pose(-d).center, .001f)
      assertTrue(a.center + 200f * a.scale < b.center - 200f * b.scale)
      assertEquals(0f, a.yaw, .001f)
    }
  }

  @Test fun frontIsUprightAndHoldingReducesYawWithoutMovingCenters() {
    fun pose(d: Float, speed: Float) = carouselPose(d, 1280f, 400f, true, speed)
    val front = pose(0f, 0f)
    assertEquals(280f, front.center, .001f)
    assertEquals(0f, front.yaw, .001f)
    assertEquals(1f, front.scale, .001f)
    for (d in 1..5) {
      val a = pose(d.toFloat(), 0f)
      val b = pose(d.toFloat(), 1f)
      val prev = pose(d - 1f, 0f)
      assertTrue(a.center > prev.center && a.scale < prev.scale)
      assertTrue(abs(b.yaw) < abs(a.yaw))
      assertEquals(a.center, b.center, .001f)
    }
  }
}
