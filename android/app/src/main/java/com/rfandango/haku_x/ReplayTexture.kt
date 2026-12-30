package com.rfandango.haku_x

/** A successful upload is reusable until the renderer submits another image.
 * Periodically refresh even if the driver or window stops reporting timestamps. */
internal class ReplayTexture {
  private var uploaded = 0L
  private var refreshedUs = 0L

  fun reset() { uploaded = 0L }

  fun markUploaded(stamp: Long, timeUs: Long) {
    uploaded = stamp
    refreshedUs = timeUs
  }

  fun canReuse(stamp: Long, timeUs: Long): Boolean =
    stamp > 0L && stamp == uploaded && timeUs - refreshedUs in 1L until 250_000L
}
