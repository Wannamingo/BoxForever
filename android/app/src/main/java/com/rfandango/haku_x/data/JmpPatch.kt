package com.rfandango.haku_x.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.CRC32

/** A JMP works on the complete file, in order, before XBE loading. */
internal class JmpPatch private constructor(
  val title: String, val region: String, val version: String, val author: String, val notes: String,
  val records: List<Record>, val target: Target,
) {
  enum class Problem { FORMAT, TITLE, REGION, CRC, LIMIT, MATCH, RANGE, IMAGE, EMPTY, CHANGED }
  class Invalid(val problem: Problem, val record: Int = 0) : IllegalArgumentException(problem.name)
  class Record(val label: String, val enabled: Boolean, val find: ByteArray?, val offset: Long?, val bytes: ByteArray)
  data class Target(val titleId: Long?, val checksums: Set<Long>, val revisions: Set<Long>, val regionMask: Int) {
    fun mismatch(id: Long, revision: Long, regions: Int, actual: Long?): Problem? = when {
      id == 0L || (titleId != null && id != titleId) || (revisions.isNotEmpty() && revision !in revisions) -> Problem.TITLE
      regionMask != 0 && regions != 0 && regionMask and regions == 0 -> Problem.REGION
      actual != null && checksums.isNotEmpty() && actual !in checksums -> Problem.CRC
      else -> null
    }
  }
  val titleId get() = target.titleId
  val crc get() = target.checksums.firstOrNull()
  val defaults get() = records.indices.filterTo(mutableSetOf()) { records[it].enabled }
  val needsConfirmation get() = crc == null || titleId == null || target.regionMask == 0

  fun checkSource(source: ByteArray, gameId: Long, revision: Long, regions: Int): Long {
    val mask = validateImage(source, gameId, revision)
    val actual = CRC32().apply { update(source) }.value
    target.mismatch(gameId, revision, regions, actual)?.let { throw Invalid(it) }
    target.mismatch(gameId, revision, mask, actual)?.let { throw Invalid(it) }
    return actual
  }

  fun patched(source: ByteArray, selected: Set<Int>, limit: Int, gameId: Long, revision: Long, regions: Int): ByteArray {
    checkSource(source, gameId, revision, regions)
    if (selected.isEmpty() || selected.any { it !in records.indices }) throw Invalid(Problem.EMPTY)
    val size = selected.fold(source.size.toLong()) { n, i ->
      val r = records[i]
      if (r.find == null && r.offset == null) n + r.bytes.size else n
    }
    if (size > limit) throw Invalid(Problem.LIMIT)
    val out = source.copyOf(size.toInt())
    var end = source.size
    var budget = 512L * 1024 * 1024
    records.forEachIndexed { index, r ->
      if (index !in selected) return@forEachIndexed
      val pos = when {
        r.find != null -> {
          budget -= end
          if (budget < 0) throw Invalid(Problem.LIMIT, index + 1)
          first(out, end, r.find).also { if (it < 0) throw Invalid(Problem.MATCH, index + 1) }
        }
        r.offset != null -> {
          if (r.offset + r.bytes.size > end) throw Invalid(Problem.RANGE, index + 1)
          r.offset.toInt()
        }
        else -> end.also { end += r.bytes.size }
      }
      r.bytes.copyInto(out, pos)
    }
    validateImage(out, gameId, revision)
    if (source.contentEquals(out)) throw Invalid(Problem.EMPTY)
    return out
  }

  companion object {
    const val MAX_PATCH = 2 * 1024 * 1024
    private val marker = Regex("""#\s*Jay['’]s Magic Patcher(?:\s.*)?""", RegexOption.IGNORE_CASE)
    private val crcTag = Regex("""\{([0-9A-Fa-f]{8})\}""")
    private val titleTag = Regex("""(?i)\b(?:0x)?([0-9a-f]{8})\b""")
    private val headers = listOf("system", "game-title", "region", "version", "author", "notes")
    fun matches(prefix: ByteArray) = String(prefix, 0, minOf(prefix.size, 48), Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
      .let { it.startsWith("#Jay", true) || it.startsWith("# Jay", true) }

    fun parse(input: ByteArray): JmpPatch {
      if (input.size > MAX_PATCH) throw Invalid(Problem.LIMIT)
      val text = input.toString(Charsets.UTF_8).removePrefix("\uFEFF")
      if (text.count { it == '\n' || it == '\r' } > 8192 || '\u0000' in text) throw Invalid(Problem.LIMIT)
      val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.iterator()
      fun next() = if (lines.hasNext()) lines.next() else throw Invalid(Problem.FORMAT)
      if (!marker.matches(next())) throw Invalid(Problem.FORMAT)
      val meta = headers.map { name ->
        val s = next()
        if (!s.startsWith("$name=", true) || s.length > 8192) throw Invalid(Problem.FORMAT)
        s.substringAfter('=').trim().replace(Regex("(?i)<br\\s*/?>"), " ").replace('\t', ' ')
      }
      if (!meta[0].equals("Xbox", true)) throw Invalid(Problem.FORMAT)
      val version = meta[3]
      val target = target(version, meta[2])
      val records = mutableListOf<Record>()
      while (lines.hasNext()) {
        val comment = next()
        if (!comment.startsWith('#')) throw Invalid(Problem.FORMAT, records.size + 1)
        if (records.size >= 256 || comment.length > 1024) throw Invalid(Problem.LIMIT)
        val label = comment.drop(1).replace("[-]", "").trim().ifBlank { "#" + (records.size + 1) }
        val on = "[-]" !in comment
        val line = next()
        if (':' in line) {
          val field = line.substringBefore(':').trim().lowercase(Locale.ROOT)
          val offset = if (field == "append") null else {
            val digits = field.removePrefix("0x")
            if (!digits.matches(Regex("[0-9a-f]{1,8}"))) throw Invalid(Problem.FORMAT, records.size + 1)
            digits.toLong(16)
          }
          records += Record(label, on, null, offset, hex(line.substringAfter(':')))
        } else {
          val find = hex(line)
          val replacement = hex(next())
          if (find.size != replacement.size) throw Invalid(Problem.FORMAT, records.size + 1)
          records += Record(label, on, find, null, replacement)
        }
      }
      if (records.isEmpty()) throw Invalid(Problem.EMPTY)
      return JmpPatch(meta[1], meta[2], version, meta[4], meta[5], records, target)
    }

    // A bracketed release number is not another Title ID. Reject ambiguous combinations.
    private val releaseTag = Regex("""\[(?:Version\s+)?([0-9A-Fa-f]{8})\]""", RegexOption.IGNORE_CASE)
    fun target(version: String, region: String): Target {
      val checksums = crcTag.findAll(version).map { it.groupValues[1].toLong(16) }.toSet()
      val revisions = releaseTag.findAll(version).map { it.groupValues[1].toLong(16) }.toSet()
      val plain = version.replace(crcTag, " ").replace(releaseTag, " ")
      if ('{' in plain || '}' in plain) throw Invalid(Problem.FORMAT)
      val ids = titleTag.findAll(plain).map { it.groupValues[1].toLong(16) }.distinct().toList()
      if (ids.size > 1 || checksums.size > 64 || revisions.size > 32) throw Invalid(Problem.FORMAT)
      return Target(ids.singleOrNull(), checksums, revisions, regions(region))
    }

    private fun regions(raw: String): Int {
      val name = raw.uppercase(Locale.ROOT).replace("NTSC-JPN", "JPN").replace("NTSC-J", "JPN")
        .replace("NTSC-USA", "USA").replace("NTSC-U", "USA")
      if (name in setOf("ALL REGIONS", "GLOBAL", "ALL", "WORLD", "WORLDWIDE", "REGION FREE")) return 7
      var mask = 0
      for (key in name.split(Regex("[^A-Z]+"))) mask = mask or when (key) {
        "NTSC", "USA", "US", "NA" -> 1
        "JP", "JAPAN", "JAP", "JPN" -> 2
        "PAL", "EUR", "EU", "EUROPE", "AUS" -> 4
        else -> 0
      }
      return mask
    }

    private fun hex(raw: String): ByteArray {
      val s = raw.filterNot(Char::isWhitespace)
      if (s.isEmpty() || s.length % 2 != 0) throw Invalid(Problem.FORMAT)
      fun digit(i: Int) = s[i].digitToIntOrNull(16) ?: throw Invalid(Problem.FORMAT)
      return ByteArray(s.length / 2) { ((digit(2 * it) shl 4) or digit(2 * it + 1)).toByte() }
    }

    // KMP keeps repeated zeroes and long near-matches linear.
    private fun first(data: ByteArray, end: Int, pattern: ByteArray): Int {
      val fallback = IntArray(pattern.size)
      var j = 0
      for (i in 1 until pattern.size) {
        while (j > 0 && pattern[i] != pattern[j]) j = fallback[j - 1]
        if (pattern[i] == pattern[j]) j++
        fallback[i] = j
      }
      j = 0
      for (i in 0 until end) {
        while (j > 0 && data[i] != pattern[j]) j = fallback[j - 1]
        if (data[i] == pattern[j]) j++
        if (j == pattern.size) return i + 1 - j
      }
      return -1
    }

    private fun validateImage(data: ByteArray, id: Long, revision: Long): Int {
      val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
      fun u(at: Int) = b.getInt(at).toLong() and 0xffffffffL
      fun checkImage(ok: Boolean) { if (!ok) throw Invalid(Problem.IMAGE) }
      checkImage(data.size >= 0x178 && u(0) == 0x48454258L)
      val base = u(0x104)
      val header = u(0x108)
      val cert = u(0x118) - base
      val count = u(0x11c)
      val table = u(0x120) - base
      checkImage(header in 0x178L..data.size.toLong() && cert >= 0 && cert + 0xb0 <= header)
      checkImage(count in 1L..4096L && table >= 0 && table + count * 0x38 <= header)
      if (u(cert.toInt() + 8) != id || u(cert.toInt() + 0xac) != revision) throw Invalid(Problem.TITLE)
      repeat(count.toInt()) {
        val at = table.toInt() + it * 0x38
        val length = u(at + 0x10)
        checkImage(length == 0L || u(at + 0xc) + length <= data.size)
      }
      return u(cert.toInt() + 0xa0).toInt() and 7
    }
  }
}
