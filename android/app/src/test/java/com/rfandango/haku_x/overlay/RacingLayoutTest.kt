package com.rfandango.haku_x.overlay

import com.rfandango.haku_x.OnScreenController.Button
import com.rfandango.haku_x.data.RacingBindings
import com.rfandango.haku_x.input.TouchButtonState
import com.rfandango.haku_x.data.TouchControlProfile
import com.rfandango.haku_x.data.RacingSteering
import com.rfandango.haku_x.input.GameGyroscope
import org.junit.Assert.*
import org.junit.Test

class RacingLayoutTest {
  @Test fun racingCanBeSelectedForEachGameWithoutChangingTheDefault() {
    val burnout = "4541005B.2"
    assertEquals(listOf(TouchControlProfile.CLASSIC, TouchControlProfile.RACING), TouchControlProfile.availableForGame(burnout))
    assertEquals(TouchControlProfile.CLASSIC, TouchControlProfile.forGame(burnout, null))
    assertEquals(TouchControlProfile.RACING, TouchControlProfile.forGame(burnout, "racing"))
    assertEquals(TouchControlProfile.CLASSIC, TouchControlProfile.forGame("path:Games/Example.xiso", null))
    assertEquals(TouchControlProfile.RACING, TouchControlProfile.forGame("path:Games/Example.xiso", "racing"))
    assertEquals(listOf(TouchControlProfile.CLASSIC, TouchControlProfile.SHOOTER, TouchControlProfile.RACING),
      TouchControlProfile.availableForGame("4D530064.3"))
    assertEquals(RacingSteering.WHEEL, RacingSteering.fromId(null))
    assertEquals(RacingSteering.ARROWS, RacingSteering.fromId("arrows"))
  }

  @Test fun bindingsRetainAnalogTargetsAndCanBeResetWithoutChangingOtherGames() {
    val first = RacingBindings.DEFAULT.withButton(Button.RIGHT_TRIGGER, Button.A)
      .withButton(Button.LEFT_TRIGGER, Button.RIGHT_STICK_DOWN)
    val second = RacingBindings.DEFAULT.withButton(Button.RIGHT_TRIGGER, Button.RIGHT_STICK_UP)
    assertEquals(first, RacingBindings.parse(first.encode()))
    assertEquals(second, RacingBindings.parse(second.encode()))
    assertEquals(Button.A, first[Button.RIGHT_TRIGGER])
    assertEquals(Button.RIGHT_STICK_UP, second[Button.RIGHT_TRIGGER])
    assertEquals(Button.RIGHT_TRIGGER, RacingBindings.fromStored(null)[Button.RIGHT_TRIGGER])
    assertEquals(RacingBindings.DEFAULT, second.withButton(Button.RIGHT_TRIGGER, Button.RIGHT_TRIGGER))
    assertNull(RacingBindings.parse("RIGHT_TRIGGER=A,RIGHT_TRIGGER=B"))
    assertNull(RacingBindings.parse("RIGHT_TRIGGER=UNKNOWN"))
  }

  @Test fun aSharedButtonRemainsHeldAcrossPedalAndDpadReleases() {
    val bindings = RacingBindings.DEFAULT.withButton(Button.RIGHT_TRIGGER, Button.A)
      .withButton(Button.DPAD_UP, Button.A).withButton(Button.DPAD_RIGHT, Button.A)
    val reports = mutableListOf<Set<Button>>()
    val state = TouchButtonState(reports::add)
    state.replace(ControlId.RIGHT_TRIGGER, setOf(bindings[Button.RIGHT_TRIGGER]))
    state.replace(ControlId.DPAD, setOf(bindings[Button.DPAD_UP]))
    state.replace(ControlId.RIGHT_TRIGGER, emptySet())
    state.replace(ControlId.DPAD, setOf(bindings[Button.DPAD_RIGHT]))
    state.replace(ControlId.DPAD, emptySet())
    assertEquals(listOf(setOf(Button.A), emptySet<Button>()), reports)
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
