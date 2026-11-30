package com.rfandango.haku_x.data

import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Random access to a CISO stream over caller-owned, seekable file parts. */
internal class CsoImage(private val parts: List<FileChannel>) : AutoCloseable {
  private companion object {
    const val HEADER = 24
    const val SECTOR = 2048
    const val MAX_INDEX = 32 * 1024 * 1024
    const val OFFSET_MASK = 0x7fff_ffffL
    const val CACHE_SECTORS = 32
    const val COMPRESSION_OVERHEAD = 64
  }

  private val partOffsets = LongArray(parts.size + 1)
  private val table: java.nio.IntBuffer
  private val resets: IntArray
  private val alignment: Int
  private val padding: Int
  private val version: Int
  private val sectors: Int
  private val lastEnd: Long
  private val input: ByteBuffer
  private val inflater: Inflater?
  private val overflow = ByteArray(1)
  private val cache = Array(CACHE_SECTORS) { ByteArray(SECTOR) }
  private val cachedSectors = IntArray(CACHE_SECTORS) { -1 }
  val length: Long

  init {
    if (parts.isEmpty()) throw EOFException("Missing CSO image")
    for ((i, part) in parts.withIndex()) {
      val bytes = part.size()
      if (bytes <= 0) throw EOFException("Empty CSO part")
      if (bytes > Long.MAX_VALUE - partOffsets[i]) throw IOException("Oversize CSO image")
      partOffsets[i + 1] = partOffsets[i] + bytes
    }
    val header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
    readPhysical(header, 0)
    val magic = header.int
    val headerSize = header.int
    length = header.long
    val sectorSize = header.int
    version = header.get().toInt() and 255
    alignment = header.get().toInt() and 255
    if (magic != 0x4f534943 || headerSize != HEADER || version !in 1..2 ||
      sectorSize != SECTOR || alignment > 11 || length <= 0 || length % SECTOR != 0L) {
      throw IOException("Invalid CISO header")
    }
    padding = (1 shl alignment) - 1
    val entries = length / SECTOR + 1
    if (entries > MAX_INDEX / Int.SIZE_BYTES) throw IOException("Oversize CSO index")
    sectors = entries.toInt() - 1
    val bytes = entries.toInt() * Int.SIZE_BYTES
    val index = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
    readPhysical(index, HEADER.toLong())
    table = index.asIntBuffer()
    if (position(0) < HEADER + bytes || table[sectors] < 0) throw IOException("Invalid CSO index endpoints")

    // xdvdfs indexes the concatenated stream. Repackinator also reads sets in
    // which a new part starts at an index entry whose position is zero.
    val starts = ArrayList<Int>()
    for (sector in 1 until sectors) {
      if (position(sector) == 0L) {
        if (version != 2) throw IOException("Unexpected CSO part boundary")
        if (starts.size == parts.lastIndex) throw EOFException("Missing CSO part after sector $sector")
        starts += sector
      }
    }
    resets = starts.toIntArray()
    if (resets.isNotEmpty() && resets.size != parts.lastIndex) throw IOException("Unexpected extra CSO part")
    val limit = if (resets.isEmpty()) partOffsets.last() else partOffsets.last() - partOffsets[parts.lastIndex]
    val end = position(sectors)
    if (end > limit) throw EOFException("Truncated CSO image")
    if (resets.isEmpty() && end <= partOffsets[parts.lastIndex]) throw IOException("Unexpected extra CSO data part")
    // A writer may round the final table entry down instead of padding the file.
    lastEnd = if (limit - end <= padding) limit else end

    var part = 0
    for (sector in 0 until sectors) {
      val boundary = part < resets.size && resets[part] == sector + 1
      val partSize = if (resets.isEmpty()) partOffsets.last() else partOffsets[part + 1] - partOffsets[part]
      val start = position(sector)
      val stop = when {
        boundary -> partSize
        sector + 1 == sectors -> lastEnd
        else -> position(sector + 1)
      }
      val span = stop - start
      if (stop > partSize) throw EOFException("Truncated CSO sector $sector")
      if (span <= 0 || span > SECTOR + padding + COMPRESSION_OVERHEAD ||
        (isPlain(sector) && span !in SECTOR.toLong()..(SECTOR + padding).toLong())) {
        throw IOException("Invalid CSO index at sector $sector")
      }
      if (boundary) part++
    }
    input = ByteBuffer.allocate(SECTOR + padding + COMPRESSION_OVERHEAD).order(ByteOrder.LITTLE_ENDIAN)
    inflater = if (version == 1) Inflater(true) else null
  }

  fun read(offset: Long, count: Int, out: ByteArray): Int {
    if (offset < 0 || count !in 0..out.size) throw IOException("Invalid CSO read")
    if (offset >= length) return 0
    val total = minOf(count.toLong(), length - offset).toInt()
    var copied = 0
    while (copied < total) {
      val at = offset + copied
      val sector = (at / SECTOR).toInt()
      val within = (at % SECTOR).toInt()
      val slot = sector % CACHE_SECTORS
      if (cachedSectors[slot] != sector) {
        cachedSectors[slot] = -1
        decode(sector, cache[slot])
        cachedSectors[slot] = sector
      }
      val bytes = minOf(total - copied, SECTOR - within)
      cache[slot].copyInto(out, copied, within, within + bytes)
      copied += bytes
    }
    return total
  }

  private fun position(index: Int): Long = (table[index].toLong() and OFFSET_MASK) shl alignment

  private fun isPlain(sector: Int): Boolean = if (version == 1) table[sector] < 0 else table[sector] >= 0

  private fun decode(sector: Int, out: ByteArray) {
    val part = if (resets.isEmpty()) 0 else {
      val found = resets.binarySearch(sector)
      if (found >= 0) found + 1 else -found - 1
    }
    val at = position(sector)
    val fileOffset = partOffsets[part] + at
    if (isPlain(sector)) {
      readPhysical(ByteBuffer.wrap(out), fileOffset)
      return
    }
    val end = when {
      sector + 1 == sectors -> lastEnd
      part < resets.size && resets[part] == sector + 1 -> partOffsets[part + 1] - partOffsets[part]
      else -> position(sector + 1)
    }
    val bytes = (end - at).toInt()
    input.clear()
    input.limit(bytes)
    readPhysical(input, fileOffset)
    val deflate = inflater
    if (deflate != null) {
      deflate.reset()
      deflate.setInput(input.array(), 0, bytes)
      try {
        if (deflate.inflate(out) != SECTOR ||
          (!deflate.finished() && deflate.inflate(overflow) != 0) ||
          !deflate.finished() || deflate.remaining > padding) throw IOException("Invalid CSO DEFLATE sector $sector")
      } catch (error: DataFormatException) {
        throw IOException("Invalid CSO DEFLATE sector $sector", error)
      }
    } else {
      if (bytes < 4) throw IOException("Missing CSO LZ4 size at sector $sector")
      val info = input.int
      val length = info and Int.MAX_VALUE
      if (length <= 0 || length > bytes - 4 || bytes - 4 - length > padding) {
        throw IOException("Invalid CSO LZ4 size at sector $sector")
      }
      if (info < 0) {
        if (length != SECTOR) throw IOException("Invalid stored LZ4 sector $sector")
        input.get(out)
      } else Lz4Block.decode(input.array(), 4, 4 + length, out)
    }
  }

  private fun readPhysical(buffer: ByteBuffer, offset: Long) {
    if (offset < 0 || offset > partOffsets.last() - buffer.remaining()) throw EOFException("Truncated CSO data")
    var at = offset
    val end = buffer.limit()
    while (buffer.position() < end) {
      val found = partOffsets.binarySearch(at)
      val part = if (found >= 0) found else -found - 2
      val count = minOf((end - buffer.position()).toLong(), partOffsets[part + 1] - at).toInt()
      buffer.limit(buffer.position() + count)
      while (buffer.hasRemaining()) {
        val bytes = parts[part].read(buffer, at - partOffsets[part])
        if (bytes <= 0) throw EOFException("Truncated CSO part ${part + 1}")
        at += bytes
      }
    }
    buffer.flip()
  }

  override fun close() { inflater?.end() }
}
