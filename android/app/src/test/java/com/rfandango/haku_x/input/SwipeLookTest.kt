package com.rfandango.haku_x.input

import com.rfandango.haku_x.data.TouchControlProfile
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeLookTest {
  private val axes = mutableListOf<Pair<Float, Float>>()
  private val look = SwipeLook { x, y -> axes += x to y }

  @Test fun startingAndHoldingAreNeutral() {
    look.begin(400f, 200f, 0)
    assertFalse(look.move(400f, 200f, 16, 600))
    assertTrue(axes.isEmpty())
  }

  @Test fun swipesUseDirectionAndAreClampedRadially() {
    look.begin(400f, 200f, 0)
    assertTrue(look.move(700f, 100f, 16, 600))
    val (x, y) = axes.single()
    assertTrue(x > 0f && y < 0f)
    assertEquals(1f, hypot(x, y), 0.0001f)
    look.idle()
    assertEquals(0f to 0f, axes.last())
  }

  @Test fun aNewFingerDoesNotInheritThePreviousPosition() {
    look.begin(400f, 200f, 0)
    look.move(410f, 200f, 16, 600)
    look.begin(800f, 100f, 20)
    assertEquals(0f to 0f, axes.last())
    assertTrue(look.move(799f, 100f, 36, 600))
    assertTrue(axes.last().first in -0.4f..-0.24f)
  }

  @Test fun onlyHalo2UsesTheOptInProfile() {
    assertEquals(TouchControlProfile.SHOOTER, TouchControlProfile.forGame("4D530064.1", "shooter"))
    assertEquals(TouchControlProfile.CLASSIC, TouchControlProfile.forGame("4D530064.1", null))
    assertEquals(TouchControlProfile.CLASSIC, TouchControlProfile.forGame("4541005B.2", "shooter"))
  }
}
