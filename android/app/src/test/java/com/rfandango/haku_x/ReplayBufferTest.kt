package com.rfandango.haku_x

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayBufferTest {
  @Test fun clipIncludesTwentySecondsAndStartsAtPreviousKeyframe() {
    val replay = ReplayBuffer()
    for (frame in 0..51) {
      val time = frame * 500_000L
      replay.add(ReplayBuffer.Packet(time, byteArrayOf(1), frame % 2 == 0), isVideo = true)
      replay.add(ReplayBuffer.Packet(time, byteArrayOf(2)), isVideo = false)
    }
    val clip = checkNotNull(replay.clip())
    assertTrue(clip.video.first().key)
    assertEquals(5_000_000L, clip.video.first().timeUs)
    assertEquals(25_500_000L, clip.video.last().timeUs)
    assertEquals(clip.video.first().timeUs, clip.audio.first().timeUs)
  }

  @Test fun pressureDropsWholeGopsAndOlderAudio() {
    val replay = ReplayBuffer(maxBytes = 9)
    for (frame in 0..7) {
      val time = frame * 500_000L
      replay.add(ReplayBuffer.Packet(time, byteArrayOf(1), frame % 2 == 0), isVideo = true)
      replay.add(ReplayBuffer.Packet(time, byteArrayOf(2)), isVideo = false)
    }
    val clip = checkNotNull(replay.clip())
    assertTrue(clip.video.first().key)
    assertEquals(2_000_000L, clip.video.first().timeUs)
    assertTrue(clip.audio.all { it.timeUs >= clip.video.first().timeUs })
    assertTrue((clip.video + clip.audio).sumOf { it.bytes.size } <= 9)
  }

  @Test fun waitsForSyncFrameAndBothTracks() {
    val replay = ReplayBuffer()
    replay.add(ReplayBuffer.Packet(0, byteArrayOf(1)), isVideo = true)
    replay.add(ReplayBuffer.Packet(500_000, byteArrayOf(1), key = true), isVideo = true)
    replay.add(ReplayBuffer.Packet(1_000_000, byteArrayOf(1)), isVideo = true)
    assertNull(replay.clip())
    replay.add(ReplayBuffer.Packet(1_000_000, byteArrayOf(2)), isVideo = false)
    val clip = checkNotNull(replay.clip())
    assertEquals(listOf(500_000L, 1_000_000L), clip.video.map { it.timeUs })
  }
}
