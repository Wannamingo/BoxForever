package com.rfandango.haku_x

/** Positions are relative to the captured game surface, excluding the app's overlays. */
internal data class CaptionBand(val top: Int, val bottom: Int) {
  companion object {
    fun forRegion(height: Int, region: Int): CaptionBand {
      require(height > 0)
      val span = (height * 38 / 100).coerceAtLeast(1)
      val start = when (region) {
        1 -> (height - span) / 2
        2 -> 0
        else -> height - span
      }
      return CaptionBand(start,start + span)
    }
  }
}

internal data class CaptionLine(val text: String, val x: Int, val y: Int, val right: Int, val bottom: Int)

internal object CaptionText {
  private val spaces = Regex("\\s+")
  fun extract(lines: List<CaptionLine>, width: Int, height: Int, japanese: Boolean): String {
    if (width <= 0 || height <= 0) return ""
    // OCR may split one line at a wide space or at punctuation. Join the
    // fragments in reading order before filtering out isolated HUD elements.
    val pieces = lines.mapNotNull { line ->
      val value = line.text.trim().replace(spaces," ")
      if (value.isEmpty() || value.length > 200 || line.bottom - line.y < 7 ||
          line.right <= 0 || line.x >= width || line.right <= line.x ||
          line.bottom <= 0 || line.y >= height) return@mapNotNull null
      line.copy(text = value)
    }.sortedBy { it.x }
    val rows = mutableListOf<CaptionLine>()
    val separator = if (japanese) "" else " "
    for (piece in pieces) {
      val match = rows.indexOfLast { row ->
        val overlap = minOf(row.bottom,piece.bottom) - maxOf(row.y,piece.y)
        val size = minOf(row.bottom-row.y,piece.bottom-piece.y)
        overlap * 2 >= size && piece.x-row.right in (-size/2)..(size*2)
      }
      if (match < 0) rows += piece
      else {
        val row = rows[match]
        rows[match] = CaptionLine(row.text+separator+piece.text,row.x,minOf(row.y,piece.y),
          piece.right,maxOf(row.bottom,piece.bottom))
      }
    }
    val candidates = rows.filter { line ->
      val letters = line.text.count { if (japanese) it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff'
        else it.isLetter() && it.code <= 0x024f }
      line.right > width / 4 && line.x < width * 3 / 4 && letters >= (if (japanese) 1 else 2)
    }
    val anchor = candidates.minByOrNull {
      kotlin.math.abs(it.x + it.right - width) - minOf(it.right-it.x,width)/3
    } ?: return ""
    val lineHeight = (anchor.bottom-anchor.y).coerceAtLeast(8)
    return candidates.filter {
      kotlin.math.abs(it.y-anchor.y) <= lineHeight*3 &&
        it.bottom - it.y in (lineHeight/2)..(lineHeight*2)
    }.sortedBy { kotlin.math.abs(it.y-anchor.y) }.take(3)
      .sortedBy { it.y }.map { it.text }.distinct().joinToString(separator).take(400)
  }
}

/** At most one translation and a single replacement caption are pending.
 * Each session has a separate cache. Only the current text can be displayed. */
internal class CaptionFeed {
  private val cache = object : LinkedHashMap<String,String>(48,0.75f,true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,String>?) = size > 48
  }
  var current = ""
    private set
  private var pending: String? = null
  private var emptyCount = 0
  private var lastScan = -1L
  private var fingerprint = 0L

  fun needsScan(hash: Long, now: Long): Boolean {
    if (lastScan >= 0 && hash == fingerprint && now - lastScan < 1800 && emptyCount != 1) return false
    fingerprint = hash
    lastScan = now
    return true
  }

  fun observe(text: String) {
    if (text.isEmpty()) {
      if (++emptyCount < 2) return
    } else emptyCount = 0
    current = text
  }

  fun rendered(): String? = cache[current]
  fun request(): String? {
    if (pending != null || current.isEmpty() || cache.containsKey(current)) return null
    pending = current
    return current
  }
  fun complete(source: String, result: String?) {
    if (source != pending) return
    pending = null
    if (!result.isNullOrBlank()) cache[source] = result
  }
  fun clearScreen() {
    current = ""
    emptyCount = 0
    lastScan = -1
  }
}
