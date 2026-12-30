package com.rfandango.haku_x.data

internal class PresentationMetrics private constructor(private val fields: LongArray) {
  data class Intervals(
    val count: Long,
    val p95Us: Long,
    val p99Us: Long,
    val maxUs: Long,
    val longGaps: Long,
    val ageUs: Long,
    val fpsMilli: Long,
    val lowMilli: Long = 0,
  ) {
    val fps get() = fpsMilli / 1000.0
    val hasHitch get() = longGaps > 0 || p95Us > 0 && ageUs / 2 > p95Us
  }

  val sampleUs get() = fields[1]
  val guest get() = series(0)
  val queued get() = series(1)
  val displayed get() = series(2)

  private fun series(index: Int): Intervals? {
    val i = COUNTERS + index * 8
    if (fields[i] != 1L) return null
    return Intervals(fields[i + 1], fields[i + 2], fields[i + 3], fields[i + 4],
      fields[i + 5], fields[i + 6], fields[i + 7], fields.getOrNull(COUNTERS + 24 + index) ?: 0)
  }

  fun logFields() = fields.joinToString(" ")

  fun lossSummary() =
    "producer ${fields[2]}, guest ${fields[3]}, unique queued ${fields[4]}, accepted ${fields[5]}, " +
      "displayed ${fields[6]}, repeat ${fields[7]}, shader redraw ${fields[8]}, no front ${fields[9]}, " +
      "fallback ${fields[10]}, planned ${fields[11]}, coalesced ${fields[12]}, " +
      "acquire/submit/present failures ${fields[13]}/${fields[14]}/${fields[15]}, " +
      "frames lost to those failures ${fields[16]}/${fields[17]}/${fields[18]}, " +
      "confirmed compositor loss ${fields[19]}, unresolved timings ${fields[20]}, tracking overflow ${fields[21]}"

  companion object {
    private const val COUNTERS = 22

    fun from(values: LongArray?): PresentationMetrics? =
      if ((values?.size == COUNTERS + 3 * 8 && values[0] == 1L) ||
          (values?.size == COUNTERS + 3 * 9 && values[0] == 2L)) PresentationMetrics(values) else null
  }
}
