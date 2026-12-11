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

  /** Read only the HXS1 container metadata. Native loading still validates the entire state. */
  fun savedRamMb(state: File, expectedTitle: Long? = null): Int? = runCatching {
    // state.c: 12-byte prefix, title id, XBE path/SHA-1, disc length and disc hash.
    val offset = 12 + 4 + 128 + 20 + 8 + 4
    val bytes = ByteArray(offset + Int.SIZE_BYTES)
    DataInputStream(state.inputStream()).use { it.readFully(bytes) }
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    if (header.getInt(0) != 0x31535848 || header.getInt(4) != 1 ||
      header.getInt(8) !in offset - 8..4096 || state.length() < 12L + header.getInt(8)) return@runCatching null
    if (expectedTitle != null && header.getInt(12).toUInt().toLong() != expectedTitle) return@runCatching null
    val size = header.getInt(offset)
    values.firstOrNull { it shl 20 == size }
  }.getOrNull()
}
