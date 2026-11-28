package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.rfandango.haku_x.R
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Random access to CCIM v1 logical sectors. Only the indexes and scratch sectors live in memory. */
internal object CciDisc {
  private val numbered = Regex("(.+)\\.([1-9][0-9]*)\\.cci", RegexOption.IGNORE_CASE)
  private const val SECTOR = 2048

  fun isCci(doc: GameDocuments.Doc) = doc.name.endsWith(".cci", true)

  fun isContinuation(name: String): Boolean =
    numbered.matchEntire(name)?.groupValues?.get(2)?.let { it != "1" } ?: false

  private fun parts(context: Context, doc: GameDocuments.Doc): List<GameDocuments.Doc> {
    val match = numbered.matchEntire(doc.name) ?: return listOf(doc)
    val stem = match.groupValues[1]
    val uri = doc.uri
    val parent = if (uri.scheme == "file") {
      File(uri.path.orEmpty()).parentFile?.let(Uri::fromFile)
    } else if (DocumentsContract.isTreeUri(uri)) {
      val id = DocumentsContract.getDocumentId(uri)
      val parentId = id.substringBeforeLast('/', id.substringBefore(':') + ":")
      DocumentsContract.buildDocumentUriUsingTree(uri, parentId)
    } else null
    if (parent == null) throw IOException(context.getString(R.string.cci_pick_folder))
    val siblings = GameDocuments.children(context, parent).mapNotNull { sibling ->
      val candidate = numbered.matchEntire(sibling.name)
      if (sibling.directory || candidate == null || !candidate.groupValues[1].equals(stem, true)) null
      else (candidate.groupValues[2].toIntOrNull()
        ?: throw IOException(context.getString(R.string.cci_bad_part, sibling.name))) to sibling
    }.sortedBy { it.first }
    for ((i, pair) in siblings.withIndex()) {
      if (pair.first < i + 1) throw IOException(context.getString(R.string.cci_bad_part, pair.second.name))
      if (pair.first != i + 1) throw IOException(context.getString(R.string.cci_missing_part, "$stem.${i + 1}.cci"))
    }
    if (siblings.size < 2) throw IOException(context.getString(R.string.cci_missing_part, "$stem.${siblings.size + 1}.cci"))
    return siblings.map { it.second }
  }

  private fun readFully(channel: FileChannel, target: ByteBuffer, offset: Long) {
    val start = target.position()
    while (target.hasRemaining()) {
      if (channel.read(target, offset + (target.position() - start)) <= 0) throw IOException("Unexpected end of CCI")
    }
    target.flip()
  }

  private class Part(private val stream: ParcelFileDescriptor.AutoCloseInputStream, val name: String) : AutoCloseable {
    private val channel = stream.channel
    private val table: java.nio.IntBuffer
    private val indexAt: Long
    val length: Long

    init {
      val header = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
      readFully(channel, header, 0)
      val magic = header.int
      val size = header.int
      length = header.long
      indexAt = header.long
      val sectorSize = header.int
      val version = header.get().toInt()
      val shift = header.get().toInt()
      if (magic != 0x4D494343 || size != 32 || sectorSize != SECTOR || version != 1 || shift != 2 ||
        length <= 0 || length % SECTOR != 0L || indexAt < size || indexAt % 4L != 0L) {
        throw IOException("Invalid CCIM v1 header")
      }
      val bytes = (length / SECTOR + 1) * 4
      if (bytes > 64L * 1024 * 1024 || indexAt > channel.size() - bytes) throw IOException("Invalid CCI index bounds")
      val index = ByteBuffer.allocate(bytes.toInt()).order(ByteOrder.LITTLE_ENDIAN)
      readFully(channel, index, indexAt)
      table = index.asIntBuffer()
      if (position(0) != size.toLong() || position(table.limit() - 1) != indexAt) throw IOException("Invalid CCI index endpoints")
    }

    private fun position(sector: Int) = (table[sector].toLong() and 0x7fff_ffffL) * 4

    fun decode(sector: Int, encoded: ByteArray, decoded: ByteArray) {
      val at = position(sector)
      val end = position(sector + 1)
      if (at < 32 || end > indexAt || end <= at || end - at > SECTOR) throw IOException("Invalid CCI sector $sector")
      val count = (end - at).toInt()
      if (table[sector] >= 0) {
        if (count != SECTOR) throw IOException("Invalid raw CCI sector $sector")
        readFully(channel, ByteBuffer.wrap(decoded), at)
      } else {
        readFully(channel, ByteBuffer.wrap(encoded, 0, count), at)
        val pad = encoded[0].toInt() and 255
        if (pad > 3 || count <= pad + 1) throw IOException("Invalid CCI padding at sector $sector")
        lz4(encoded, count - pad, decoded)
      }
    }

    override fun close() = stream.close()
  }

  /** Decode one raw LZ4 block, including overlapping match copies. */
  private fun lz4(src: ByteArray, end: Int, out: ByteArray) {
    var read = 1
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

  fun open(context: Context, doc: GameDocuments.Doc): ParcelFileDescriptor {
    val files = parts(context, doc)
    val opened = ArrayList<Part>()
    var io: HandlerThread? = null
    try {
      for (file in files) {
        val fd = context.contentResolver.openFileDescriptor(file.uri, "r")
          ?: throw IOException(context.getString(R.string.cci_bad_part, file.name))
        val stream = ParcelFileDescriptor.AutoCloseInputStream(fd)
        try { opened += Part(stream, file.name) } catch (e: IOException) {
          stream.close()
          throw IOException(context.getString(R.string.cci_bad_part, file.name), e)
        }
      }
      val limits = LongArray(opened.size + 1)
      for (i in opened.indices) limits[i + 1] = Math.addExact(limits[i], opened[i].length)
      val total = limits.last()
      val thread = HandlerThread("hakuX-cci-io").apply { start() }
      io = thread
      val callback = object : ProxyFileDescriptorCallback() {
        private val encoded = ByteArray(SECTOR)
        private val decoded = ByteArray(SECTOR)
        private var cached = -1L

        override fun onGetSize() = total

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
          var written = 0
          var at = offset
          var part = if (offset >= total) opened.size else limits.binarySearch(offset).let { if (it >= 0) it else -it - 2 }
          try {
            while (written < size && at < total) {
              if (at >= limits[part + 1]) part++
              val sector = at / SECTOR
              if (cached != sector) {
                cached = -1
                opened[part].decode(((at - limits[part]) / SECTOR).toInt(), encoded, decoded)
                cached = sector
              }
              val inSector = (at % SECTOR).toInt()
              val n = minOf(size - written, SECTOR - inSector)
              decoded.copyInto(data, written, inSector, inSector + n)
              at += n
              written += n
            }
          } catch (e: IOException) {
            Log.e("hakuX-source", "CCI read failed in ${opened.getOrNull(part)?.name} at $at", e)
            throw ErrnoException("CCI read", OsConstants.EIO, e)
          }
          return written
        }

        override fun onRelease() {
          opened.forEach { runCatching { it.close() } }
          thread.quitSafely()
        }
      }
      return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
    } catch (e: Exception) {
      opened.forEach { runCatching { it.close() } }
      io?.quitSafely()
      throw e
    }
  }
}
