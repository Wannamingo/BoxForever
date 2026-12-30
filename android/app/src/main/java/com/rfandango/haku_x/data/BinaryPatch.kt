package com.rfandango.haku_x.data

import java.util.zip.CRC32

internal enum class GamePatchFormat(val label: String, private val magic: ByteArray) {
  JMP("JMP", "#Jay".toByteArray()),
  IPS("IPS", "PATCH".toByteArray()),
  BPS("BPS", "BPS1".toByteArray()),
  XDELTA("xdelta", byteArrayOf(0xd6.toByte(), 0xc3.toByte(), 0xc4.toByte(), 0)),
  ;

  companion object {
    fun detect(bytes: ByteArray): GamePatchFormat? = entries.firstOrNull { format ->
      if (format == JMP) JmpPatch.matches(bytes) else bytes.size >= format.magic.size && format.magic.indices.all { bytes[it] == format.magic[it] }
    }
  }
}

internal object BinaryPatch {
  fun ips(source: ByteArray, patch: ByteArray, limit: Int): ByteArray {
    require(GamePatchFormat.detect(patch) == GamePatchFormat.IPS) { "Invalid IPS header" }
    val size = scanIps(source.size, patch, limit, null)
    return source.copyOf(size).also { scanIps(source.size, patch, limit, it) }
  }

  // Two passes determine the output size before allocating it, including an optional EOF size.
  private fun scanIps(sourceSize: Int, patch: ByteArray, limit: Int, output: ByteArray?): Int {
    val reader = Reader(patch, 5, patch.size)
    var size = sourceSize
    while (true) {
      val offset = reader.bigEndian(3)
      if (offset == 0x454f46) break
      val count = reader.bigEndian(2)
      if (count == 0) {
        val run = reader.bigEndian(2)
        val value = reader.byte().toByte()
        require(run > 0) { "Empty IPS RLE record" }
        size = maxOf(size, offset + run)
        if (output != null && offset < output.size) output.fill(value, offset, minOf(offset + run, output.size))
      } else {
        val data = reader.take(count)
        size = maxOf(size, offset + count)
        if (output != null && offset < output.size) {
          patch.copyInto(output, offset, data, data + minOf(count, output.size - offset))
        }
      }
      require(size <= limit) { "IPS output exceeds the patch limit" }
    }
    if (reader.remaining == 3) size = reader.bigEndian(3)
    require(reader.remaining == 0) { "Invalid IPS end record" }
    require(size <= limit) { "IPS output exceeds the patch limit" }
    return size
  }

  fun bps(source: ByteArray, patch: ByteArray, limit: Int): ByteArray {
    require(GamePatchFormat.detect(patch) == GamePatchFormat.BPS && patch.size >= 19) { "Invalid BPS header" }
    val footer = patch.size - 12
    val checksums = Reader(patch, footer, patch.size)
    val sourceCrc = checksums.crc()
    val targetCrc = checksums.crc()
    require(crc(patch, patch.size - 4) == checksums.crc()) { "BPS patch checksum differs" }

    val reader = Reader(patch, 4, footer)
    val sourceSize = reader.bpsNumber()
    val targetSize = reader.bpsNumber()
    reader.take(reader.bpsNumber()) // Optional metadata.
    require(source.size == sourceSize && crc(source) == sourceCrc) { "Original file does not match the BPS patch" }
    require(targetSize <= limit) { "BPS output exceeds the patch limit" }

    val target = ByteArray(targetSize)
    var position = 0
    var sourceCopy = 0
    var targetCopy = 0
    while (position < targetSize) {
      val action = reader.bpsNumber()
      val length = (action ushr 2) + 1
      require(length <= targetSize - position) { "BPS action exceeds the target size" }
      val end = position + length
      when (action and 3) {
        0 -> {
          require(end <= sourceSize) { "BPS SourceRead exceeds the original file" }
          source.copyInto(target, position, position, end)
        }
        1 -> {
          val start = reader.take(length)
          patch.copyInto(target, position, start, start + length)
        }
        2 -> {
          val start = sourceCopy.toLong() + reader.bpsOffset()
          require(start in 0L..(sourceSize - length).toLong()) { "Invalid BPS SourceCopy offset" }
          sourceCopy = start.toInt() + length
          source.copyInto(target, position, start.toInt(), sourceCopy)
        }
        3 -> {
          val start = targetCopy.toLong() + reader.bpsOffset()
          require(start >= 0L && start < position) { "Invalid BPS TargetCopy offset" }
          targetCopy = start.toInt()
          for (index in position until end) target[index] = target[targetCopy++]
        }
      }
      position = end
    }
    require(reader.remaining == 0) { "Unexpected data after BPS actions" }
    require(crc(target) == targetCrc) { "BPS target checksum differs" }
    return target
  }

  private fun crc(bytes: ByteArray, length: Int = bytes.size): Long =
    CRC32().apply { update(bytes, 0, length) }.value

  private class Reader(private val data: ByteArray, private var position: Int, private val end: Int) {
    val remaining get() = end - position

    fun take(count: Int): Int {
      require(count in 0..remaining) { "Truncated patch" }
      val start = position
      position += count
      return start
    }

    fun byte(): Int = data[take(1)].toInt() and 0xff

    fun bigEndian(width: Int): Int {
      var value = 0
      repeat(width) { value = (value shl 8) or byte() }
      return value
    }

    fun crc(): Long {
      var value = 0L
      repeat(4) { value = value or (byte().toLong() shl (8 * it)) }
      return value
    }

    fun bpsNumber(): Int {
      var value = 0L
      var factor = 1L
      repeat(5) {
        val digit = byte()
        value += (digit and 0x7f) * factor
        require(value <= Int.MAX_VALUE) { "BPS number exceeds the patch limit" }
        if (digit and 0x80 != 0) return value.toInt()
        factor = factor shl 7
        value += factor
      }
      error("Invalid BPS number")
    }

    fun bpsOffset(): Int {
      val value = bpsNumber()
      val distance = value ushr 1
      return if (value and 1 == 0) distance else -distance
    }
  }
}
