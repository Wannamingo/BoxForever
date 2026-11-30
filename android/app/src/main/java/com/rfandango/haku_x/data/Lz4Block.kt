package com.rfandango.haku_x.data

import java.io.IOException

/** A raw LZ4 block whose decoded size is known from the enclosing disc format. */
internal object Lz4Block {
  fun decode(src: ByteArray, start: Int, end: Int, out: ByteArray) {
    var read = start
    var write = 0
    fun length(nibble: Int): Int {
      var length = nibble
      if (nibble == 15) {
        var next: Int
        do {
          if (read == end) throw IOException("Truncated LZ4 length")
          next = src[read++].toInt() and 255
          length += next
          if (length > out.size) throw IOException("Oversize LZ4 run")
        } while (next == 255)
      }
      return length
    }
    while (read < end) {
      val token = src[read++].toInt() and 255
      val literals = length(token ushr 4)
      if (literals > end - read || literals > out.size - write) throw IOException("Invalid LZ4 literal run")
      src.copyInto(out, write, read, read + literals)
      read += literals
      write += literals
      if (read == end) break
      if (end - read < 2) throw IOException("Truncated LZ4 offset")
      val offset = (src[read].toInt() and 255) or ((src[read + 1].toInt() and 255) shl 8)
      read += 2
      val match = length(token and 15) + 4
      if (offset == 0 || offset > write || match > out.size - write) throw IOException("Invalid LZ4 match")
      repeat(match) { out[write] = out[write - offset]; write++ }
    }
    if (write != out.size) throw IOException("Short LZ4 sector")
  }
}
