package com.rfandango.haku_x.data

/** One section of default.xbe as the disc has it: where it loads, where its bytes are in the file, and them. */
class XbeSection(val va: Long, val raw: Long, val data: ByteArray)

/**
 * default.xbe as the disc has it: the headers' part of the file (the core reads it into the header
 * page, at base) and each section's bytes. It turns the file positions and the byte searches of a
 * mod's "offset" and "search" lines (mods/README.md) into the addresses the core patches at, and
 * says what the file holds there, so a patch made for another build of the game is told from this.
 */
class XbeImage(val base: Long, val headers: ByteArray, sections: List<XbeSection>) {
  private val headerEnd = headers.size.toLong()
  private val sections = sections.sortedBy { it.raw }

  /** Where the file's byte at `offset` is in memory, and how many bytes of its part (the headers, or a section) lie from there on; null: it is in no part. */
  private fun locate(offset: Long): Pair<Long, Long>? {
    if (offset < 0) return null
    if (offset < headerEnd) return (base + offset) to (headerEnd - offset)
    for (s in sections) {
      if (offset >= s.raw && offset < s.raw + s.data.size) return (s.va + (offset - s.raw)) to (s.raw + s.data.size - offset)
    }
    return null
  }

  /** The file's `size` bytes at `offset` (they may span parts that follow each other in the file), or null when one of them is in no part. */
  fun read(offset: Long, size: Int): ByteArray? {
    val out = ByteArray(size)
    var i = 0
    while (i < size) {
      val (part, from) = partAt(offset + i) ?: return null
      val n = minOf(part.size - from, size - i)
      System.arraycopy(part, from, out, i, n)
      i += n
    }
    return out
  }

  /** The bytes of the part (the headers, or a section) that holds the file's byte at `offset`, and where in them it is. */
  private fun partAt(offset: Long): Pair<ByteArray, Int>? {
    if (offset < 0) return null
    if (offset < headerEnd) return headers to offset.toInt()
    for (s in sections) {
      if (offset >= s.raw && offset < s.raw + s.data.size) return s.data to (offset - s.raw).toInt()
    }
    return null
  }

  /** Match the core's address lookup. A patch run always lies inside a single stored part. */
  internal fun readAddress(address: Long, size: Int): ByteArray? {
    fun read(part: ByteArray, start: Long): ByteArray? {
      val startAt = address - start
      return if (startAt >= 0 && startAt + size <= part.size) part.copyOfRange(startAt.toInt(), startAt.toInt() + size)
        else null
    }
    return read(headers, base) ?: sections.firstNotNullOfOrNull { read(it.data, it.va) }
  }

  /**
   * `bytes` written at `offset` of the file, as writes at addresses: one for each part of the file they
   * cover (a patch of the core lies in the headers or in one section). Null when a byte of them is in
   * no part: a patch made for another build of the game.
   */
  fun addressRuns(offset: Long, bytes: ByteArray): List<Pair<Long, ByteArray>>? {
    val out = ArrayList<Pair<Long, ByteArray>>()
    var i = 0
    while (i < bytes.size) {
      val (va, room) = locate(offset + i) ?: return null
      val n = minOf(room, (bytes.size - i).toLong()).toInt()
      out.add(va to bytes.copyOfRange(i, i + n))
      i += n
    }
    return out
  }

  /**
   * The addresses of the places that `find` occurs in the sections' bytes, in file order (places that
   * overlap count too), the first `limit` of them: one is a place, two or more are not an answer.
   */
  fun findAll(find: ByteArray, limit: Int): List<Long> {
    val out = ArrayList<Long>()
    if (find.isEmpty()) return out
    for (s in sections) {
      var from = 0
      while (out.size < limit) {
        val at = indexOf(s.data, find, from)
        if (at < 0) break
        out.add(s.va + at)
        from = at + 1
      }
      if (out.size >= limit) break
    }
    return out
  }

  private fun indexOf(data: ByteArray, find: ByteArray, from: Int): Int {
    val first = find[0]
    val last = data.size - find.size
    var i = from
    while (i <= last) {
      if (data[i] == first) {
        var k = 1
        while (k < find.size && data[i + k] == find[k]) k++
        if (k == find.size) return i
      }
      i++
    }
    return -1
  }
}

/** What a mod's offset or search line comes to on a disc's XBE. */
sealed class XbeResolution {
  /** The core's patch lines for it (none: the bytes are already as the mod wants them). */
  class Lines(val lines: List<String>) : XbeResolution()

  /** The line doesn't fit this disc, or isn't a patch: the mod it is in is left out whole. */
  class Rejected(val why: String) : XbeResolution()
}

/**
 * A line of a mod's [default.xbe] section that says where to patch by the file, not by an address
 * (mods/README.md), as the .JMP patch files of Jay's Magic Patcher say it, with the bytes it expects:
 *
 *   offset 0x713B: D0 02 -> 90 90   the bytes at that position of the XBE file are D0 02: it writes 90 90
 *   search 80 02 -> 00 05           80 02 occurs in one place of the sections: it writes 00 05 there
 *
 * Both are checked on the disc: an offset whose file doesn't hold the expected bytes, a search that
 * is in no place or in more than one, doesn't fit (another build of the game), and the mod is left out.
 * The core only knows patches at an address (0xADDRESS: old -> new), so ModRun turns each into some.
 */
sealed class XbePatch {
  /** `expected` is what the file holds at `offset` (and the core checks at the address), `bytes` what it becomes. */
  class Offset(val offset: Long, val expected: ByteArray, val bytes: ByteArray) : XbePatch()
  class Search(val find: ByteArray, val repl: ByteArray) : XbePatch()

  /** The core's patch lines for this patch on this XBE, or why it doesn't fit it. */
  fun resolve(image: XbeImage): XbeResolution = when (this) {
    is Offset -> {
      val now = image.read(offset, expected.size)
      val runs = if (now == null) null else image.addressRuns(offset, expected)
      when {
        now == null || runs == null -> XbeResolution.Rejected("0x%X is not in this XBE file".format(offset))
        !now.contentEquals(expected) ->
          XbeResolution.Rejected("0x%X holds %s here, not the %s it expects: another build of the game".format(offset, hex(now), hex(expected)))
        else -> {
          var i = 0
          XbeResolution.Lines(runs.flatMap { (va, old) ->
            val neu = bytes.copyOfRange(i, i + old.size)
            i += old.size
            changes(va, old, neu)
          })
        }
      }
    }
    is Search -> {
      val at = image.findAll(find, 2)
      when (at.size) {
        0 -> XbeResolution.Rejected("no match in this XBE: another build of the game")
        1 -> XbeResolution.Lines(changes(at[0], find, repl))
        else -> XbeResolution.Rejected("matches in more than one place (0x%X and 0x%X): not an answer".format(at[0], at[1]))
      }
    }
  }

  companion object {
    private const val MAX_BYTES = 4096

    /**
     * The core reads a line of its manifest in 1023 characters, and a patch of 256 bytes at most:
     * a run of bytes is cut here (the line is about 100 characters and 6 for a byte).
     */
    private const val MAX_RUN = 64

    private val OFFSET = Regex("""offset\s+(?:0x)?([0-9a-f]{1,8})\s*:\s*([0-9a-f\s]+?)\s*->\s*([0-9a-f\s]+)""", RegexOption.IGNORE_CASE)
    private val SEARCH = Regex("""search\s+([0-9a-f\s]+?)\s*->\s*([0-9a-f\s]+)""", RegexOption.IGNORE_CASE)
    private val CLAIMED = Regex("""(?:offset|search)(?:\s.*)?""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** Whether a line is one of these (well made or not): an "offset" or "search" line is never the core's own. */
    fun claims(line: String): Boolean = CLAIMED.matches(line.substringBefore('#').trim())

    /** The patch a line says, or null when it isn't an offset or search line, or is not well made. */
    fun parse(line: String): XbePatch? {
      val t = line.substringBefore('#').trim()
      OFFSET.matchEntire(t)?.let { m ->
        val expected = bytes(m.groupValues[2]) ?: return null
        val neu = bytes(m.groupValues[3]) ?: return null
        return if (expected.size == neu.size) Offset(m.groupValues[1].toLong(16), expected, neu) else null
      }
      SEARCH.matchEntire(t)?.let { m ->
        val find = bytes(m.groupValues[1]) ?: return null
        val repl = bytes(m.groupValues[2]) ?: return null
        return if (find.size == repl.size) Search(find, repl) else null
      }
      return null
    }

    /** Hex pairs, spaces anywhere: the bytes, or null when there are none, a half byte, or too many. */
    private fun bytes(text: String): ByteArray? {
      val s = text.filter { !it.isWhitespace() }
      if (s.isEmpty() || s.length % 2 != 0 || s.length / 2 > MAX_BYTES) return null
      return ByteArray(s.length / 2) { ((Character.digit(s[it * 2], 16) shl 4) or Character.digit(s[it * 2 + 1], 16)).toByte() }
    }

    /** Bytes as the patch lines write them: "DB 44 24 68". */
    fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    /** A patch line each for the runs of bytes that `neu` changes of `old` at an address: the core checks the old ones. */
    private fun changes(va: Long, old: ByteArray, neu: ByteArray): List<String> {
      val lines = ArrayList<String>()
      var i = 0
      while (i < old.size) {
        if (old[i] == neu[i]) {
          i++
          continue
        }
        var end = i
        while (end < old.size && old[end] != neu[end] && end - i < MAX_RUN) end++
        lines.add("0x%08X: %s -> %s".format(va + i, hex(old.copyOfRange(i, end)), hex(neu.copyOfRange(i, end))))
        i = end
      }
      return lines
    }
  }
}
