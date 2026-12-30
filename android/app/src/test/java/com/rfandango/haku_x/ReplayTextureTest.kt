package com.rfandango.haku_x

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayTextureTest {
  private val texture = ReplayTexture()

  @Test fun noTimestampOrUploadRequiresCapture() {
    assertFalse(texture.canReuse(7, 1))
    texture.markUploaded(0, 100)
    assertFalse(texture.canReuse(0, 200))
  }

  @Test fun onlySameSubmissionMayReuseTexture() {
    texture.markUploaded(7, 200)
    assertTrue(texture.canReuse(7, 33_533))
    assertFalse(texture.canReuse(8, 33_533))
    texture.reset()
    assertFalse(texture.canReuse(7, 33_533))
  }

  @Test fun staleOrReversedClockForcesRefresh() {
    texture.markUploaded(7, 500)
    assertFalse(texture.canReuse(7, 499))
    assertFalse(texture.canReuse(7, 500))
    assertTrue(texture.canReuse(7, 250_499))
    assertFalse(texture.canReuse(7, 250_500))
  }
}
