package com.rfandango.haku_x.data

internal object PlayControls {
  val subtitleIntervals = listOf(500L,700L,1000L,1500L,2000L)
  fun nextScanDelay(interval: Long, elapsed: Long) = maxOf(150L, interval - elapsed)
  val languages = listOf("en","ja","de","fr","it","es","pt")
  val equalizer = listOf(ExperienceSetting.GAIN, ExperienceSetting.EQ_LOW, ExperienceSetting.EQ_MID, ExperienceSetting.EQ_HIGH)
  private val fields = equalizer + listOf(ExperienceSetting.BASS, ExperienceSetting.NIGHT, ExperienceSetting.MONO)
  val profiles = listOf(
    listOf(0,0,0,0,0,0,0),
    listOf(4,1,3,1,0,0,0),
    listOf(0,2,0,1,0,0,0),
    listOf(1,1,1,2,1,0,0),
    listOf(0,-3,2,-1,0,1,0),
  ).map { fields.zip(it).toMap() }

  fun nextSlot(slot: Int, delta: Int, count: Int): Int = when {
    slot !in 1..count -> if (delta > 0) 1 else count
    else -> 1 + (slot - 1 + delta + count) % count
  }
  fun flags(options: ExperienceOptions): Int =
    options[ExperienceSetting.BASS] or (options[ExperienceSetting.NIGHT] shl 1) or
    (options[ExperienceSetting.MONO] shl 2) or (options[ExperienceSetting.AUDIO_SYNC] shl 3)
}
