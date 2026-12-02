package com.rfandango.haku_x.overlay

import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.input.GameGyroscope
import org.junit.Assert.*
import org.junit.Test

class RacingLayoutTest {
  @Test fun burnoutUsesClassicUntilTheRacingProfileIsChosen() {
    val burnout = "4541005B.2"
    assertEquals(listOf(TouchControlProfile.CLASSIC, TouchControlProfile.RACING), TouchControlProfile.availableForGame(burnout))
    assertEquals(TouchControlProfile.CLASSIC, TouchControlProfile.forGame(burnout, null))
    assertEquals(TouchControlProfile.RACING, TouchControlProfile.forGame(burnout, "racing"))
    assertEquals(TouchControlProfile.CLASSIC, TouchControlProfile.forGame("4D530064.3", "racing"))
    assertEquals(RacingSteering.WHEEL, RacingSteering.fromId(null))
    assertEquals(RacingSteering.ARROWS, RacingSteering.fromId("arrows"))
  }

  @Test fun wheelAndPedalsStayOnTheirSidesAndThePedalsDoNotOverlap() {
    for (width in listOf(1600f, 1920f, 2560f, 2800f)) {
      val layout = OverlayStore.defaults(width, 1200f, TouchControlProfile.RACING)
      val wheel = layout[ControlId.LEFT_STICK]
      val brake = layout[ControlId.LEFT_TRIGGER]
      val gas = layout[ControlId.RIGHT_TRIGGER]
      assertTrue(wheel.visible && wheel.cx < width / 2)
      assertTrue(wheel.cy + wheel.radius * RacingControlPainter.WHEEL_RADIUS < 1200f)
      assertTrue(brake.visible && gas.visible && brake.cx > width / 2 && gas.cx > brake.cx)
      assertTrue(gas.cx - brake.cx > gas.radius + brake.radius)
      assertTrue(gas.cx + gas.radius <= width)
      assertTrue(layout[ControlId.DPAD].visible && layout[ControlId.MENU].visible)
      assertTrue(layout[ControlId.X].cy < layout[ControlId.A].cy)
      assertTrue(layout[ControlId.A].cy < brake.cy)
      assertTrue(RacingControlPainter.hitScore(gas, gas.cx + gas.radius * .7f,
        gas.cy + gas.radius * .7f, RacingSteering.WHEEL) < 1f)
      assertTrue(RacingControlPainter.hitScore(wheel, wheel.cx, wheel.cy, RacingSteering.ARROWS) > 1f)
      for (direction in listOf(-1f, 1f)) {
        assertTrue(RacingControlPainter.hitScore(wheel, wheel.cx + direction * wheel.radius * .5f,
          wheel.cy, RacingSteering.ARROWS) < 1f)
      }
    }
  }

  @Test fun racingGyroReachesFullLockAtTwentyDegreesInEitherDirection() {
    fun axis(degrees: Double, racing: Boolean) = GameGyroscope.steeringAxis(Math.toRadians(degrees).toFloat(), 1f, racing)
    assertEquals(0f, axis(0.8, racing = true), 0f)
    assertEquals(1f, axis(20.0, racing = true), 0f)
    assertEquals(-1f, axis(-20.0, racing = true), 0f)
    assertTrue(axis(10.0, racing = true) > axis(10.0, racing = false))
    assertTrue(axis(20.0, racing = false) < .6f)
  }
}
