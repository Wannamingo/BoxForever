package com.rfandango.haku_x

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer

class ReplayBufferTest {
  @get:Rule val folder = TemporaryFolder()

  private fun ReplayBuffer.sample(frame: Int) {
    val time = frame * 500_000L
    add(time, ByteBuffer.wrap(byteArrayOf(1)), isVideo = true, key = frame % 2 == 0)
    add(time, ByteBuffer.wrap(byteArrayOf(2)), isVideo = false)
  }

  @Test fun clipIncludesTwentySecondsAndStartsAtPreviousKeyframe() {
    ReplayBuffer(folder.root).use { replay ->
      for (frame in 0..51) replay.sample(frame)
      checkNotNull(replay.clip()).use { clip ->
        assertTrue(clip.video.first().key)
        assertEquals(5_000_000L, clip.video.first().timeUs)
        assertEquals(25_500_000L, clip.video.last().timeUs)
        assertEquals(clip.video.first().timeUs, clip.audio.first().timeUs)
      }
    }
  }

  @Test fun pressureDropsWholeGopsAndOlderAudio() {
    ReplayBuffer(folder.root, maxBytes = 9, segmentBytes = 4).use { replay ->
      for (frame in 0..7) replay.sample(frame)
      checkNotNull(replay.clip()).use { clip ->
        assertTrue(clip.video.first().key)
        assertEquals(2_000_000L, clip.video.first().timeUs)
        assertTrue(clip.audio.all { it.timeUs >= clip.video.first().timeUs })
        assertTrue((clip.video + clip.audio).sumOf { it.size } <= 9)
        assertEquals(2, folder.root.listFiles()!!.size)
      }
    }
    assertTrue(folder.root.listFiles()!!.isEmpty())
  }

  @Test fun waitsForSyncFrameAndBothTracks() {
    ReplayBuffer(folder.root).use { replay ->
      replay.add(0, ByteBuffer.wrap(byteArrayOf(1)), isVideo = true)
      replay.add(500_000, ByteBuffer.wrap(byteArrayOf(1)), isVideo = true, key = true)
      replay.add(1_000_000, ByteBuffer.wrap(byteArrayOf(1)), isVideo = true)
      assertNull(replay.clip())
      replay.add(1_000_000, ByteBuffer.wrap(byteArrayOf(2)), isVideo = false)
      checkNotNull(replay.clip()).use { clip ->
        assertEquals(listOf(500_000L, 1_000_000L), clip.video.map { it.timeUs })
      }
    }
  }

  @Test fun threeMinuteSnapshotSurvivesPruningAndClosingTheBuffer() {
    val clip = ReplayBuffer(folder.root, seconds = 180, segmentBytes = 128).use { replay ->
      for (frame in 0..400) replay.sample(frame)
      checkNotNull(replay.clip()).also {
        assertEquals(20_000_000L, it.video.first().timeUs)
        assertEquals(200_000_000L, it.video.last().timeUs)
        for (frame in 401..800) replay.sample(frame)
      }
    }
    clip.use {
      val sample = ByteBuffer.allocate(1)
      assertEquals(clip.video.first().timeUs, clip.audio.first().timeUs)
      assertEquals(clip.video.last().timeUs, clip.audio.last().timeUs)
      for (packet in clip.video) {
        clip.read(packet, sample)
        assertEquals(1, sample.get().toInt())
      }
      for (packet in clip.audio) {
        clip.read(packet, sample)
        assertEquals(2, sample.get().toInt())
      }
    }
    assertTrue(folder.root.listFiles()!!.isEmpty())
  }
}
