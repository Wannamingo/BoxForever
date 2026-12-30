package com.rfandango.haku_x.data

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object XboxMemory {
  const val RETAIL = 64
  val values = listOf(RETAIL, 128)

  fun parse(value: String?): Int? = value?.toIntOrNull()?.takeIf { it in values }

  fun configured(gameKey: String?, storedValue: String?): Int = parse(storedValue) ?: when {
    // The Sands of Time can exhaust 64 MiB while streaming between rooms.
    gameKey?.substringBefore('.').equals("5553001D", ignoreCase = true) -> 128
    else -> RETAIL
  }

  data class StateHeader(val ramMb: Int, val version: String?) {
    fun fromOtherBuild(current: String) = version != null && version != current
  }

  fun savedRamMb(state: File, expectedTitle: Long? = null): Int? = savedHeader(state, expectedTitle)?.ramMb

  /** Only HXS1 metadata. The native loader still verifies sections and disc identity. */
  fun savedHeader(state: File, expectedTitle: Long? = null): StateHeader? = runCatching {
    // native/state/state.c, native/state/state.h. The version follows RAM, two clocks and point.
    val ramOffset = 12 + 4 + 128 + 20 + 8 + 4
    val versionOffset = ramOffset + 4 + 8 + 8 + 1
    val bytes = ByteArray(versionOffset + 32)
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    DataInputStream(state.inputStream()).use { input ->
      input.readFully(bytes, 0, ramOffset + 4)
      val length = header.getInt(8)
      if (header.getInt(0) != 0x31535848 || header.getInt(4) != 1 ||
        length !in ramOffset - 8..4096 || state.length() < 12L + length) return@runCatching null
      if (expectedTitle != null && header.getInt(12).toUInt().toLong() != expectedTitle) return@runCatching null
      val ram = values.firstOrNull { it shl 20 == header.getInt(ramOffset) } ?: return@runCatching null
      // An older short header must not take version bytes from the first section.
      val version = if (12 + length >= bytes.size) {
        input.readFully(bytes, ramOffset + 4, bytes.size - ramOffset - 4)
        String(bytes, versionOffset, 32, Charsets.US_ASCII).substringBefore('\u0000').ifBlank { null }
      } else null
      StateHeader(ram, version)
    }
  }.getOrNull()
}
