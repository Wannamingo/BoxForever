package com.rfandango.haku_x.data

import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Only metadata is kept. The executable patch is fetched at the pinned revision on demand. */
internal data class JmpIndex(val rev: String, val checked: Long, val rows: List<Row>) {
  data class Details(val version: String, val region: String, val author: String, val description: String) {
    val target = JmpPatch.target(version, region)
  }

  // Retain a fingerprint for unsupported entries to avoid downloading them on every refresh.
  data class Row(val path: String, val blob: String, val details: Details?) {
    init {
      require(validPath(path) && hash.matches(blob))
    }
    val name get() = path.substringAfterLast('/').substringBeforeLast('.')
    fun modId(source: String): String {
      val bytes = ("jay\n" + path + "\n" + source).toByteArray()
      return "jmp-" + hex(MessageDigest.getInstance("SHA-256").digest(bytes)).take(32)
    }

    fun verified(bytes: ByteArray): JmpPatch {
      verifyBlob(blob, bytes)
      val patch = JmpPatch.parse(bytes)
      require(details != null && metadata(patch) == details && patch.titleId != null && patch.titleId != 0L)
      return patch
    }
  }

  init {
    require(hash.matches(rev) && checked >= 0 && rows.size in 1..5000)
    require(rows.distinctBy { it.path }.size == rows.size)
    require(rows.any { it.details?.target?.titleId != null })
  }

  fun forGame(titleId: Long) = rows.filter { titleId != 0L && it.details?.target?.titleId == titleId }
  fun fresh(now: Long) = checked > 0 && now - checked in 0 until 24L * 3600 * 1000

  fun encode(): String {
    val entries = JSONArray()
    for (row in rows) {
      val item = JSONArray().put(row.path).put(row.blob)
      row.details?.let { item.put(it.version).put(it.region).put(it.author).put(it.description) }
      entries.put(item)
    }
    return JSONObject().put("rev", rev).put("checked", checked).put("rows", entries).toString()
  }

  companion object {
    private val hash = Regex("[0-9a-f]{40}")
    private fun validPath(path: String) = path.length in 5..768 && path.endsWith(".jmp", true) &&
      path.none { it.isISOControl() || it == '\\' } && path.split('/').all { it.isNotBlank() && it != "." && it != ".." }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun verifyBlob(blob: String, bytes: ByteArray) {
      require(bytes.size in 1..JmpPatch.MAX_PATCH)
      val digest = MessageDigest.getInstance("SHA-1")
      digest.update(("blob " + bytes.size + "\u0000").toByteArray())
      require(hex(digest.digest(bytes)) == blob) { "JMP blob mismatch" }
    }

    private fun metadata(p: JmpPatch) = Details(p.version, p.region, p.author,
      p.notes.ifBlank { p.records.first().label }.take(280))

    fun decode(text: String): JmpIndex {
      val obj = JSONObject(text)
      val list = obj.getJSONArray("rows")
      require(list.length() in 1..5000)
      val rows = List(list.length()) { i ->
        val item = list.getJSONArray(i)
        require(item.length() == 2 || item.length() == 6)
        Row(item.getString(0), item.getString(1), if (item.length() == 2) null else
          Details(item.getString(2), item.getString(3), item.getString(4), item.getString(5)))
      }
      return JmpIndex(obj.getString("rev"), obj.getLong("checked"), rows)
    }

    /** Fetch only new blobs. Never commit partial trees or unverified downloads to the cache. */
    fun rebuild(tree: String, old: JmpIndex?, now: Long,
      fetch: (String, Map<String, String>, (String, ByteArray) -> Unit) -> Unit): JmpIndex {
      val data = JSONObject(tree)
      val rev = data.getString("sha")
      require(hash.matches(rev) && !data.getBoolean("truncated"))
      val items = data.getJSONArray("tree")
      val paths = linkedMapOf<String, String>()
      for (i in 0 until items.length()) {
        val item = items.getJSONObject(i)
        val path = item.getString("path")
        if (!path.endsWith(".jmp", true) || item.getString("type") != "blob" ||
            item.getString("mode") != "100644" || item.getLong("size") !in 1..JmpPatch.MAX_PATCH.toLong()) continue
        val blob = item.getString("sha")
        require(validPath(path) && hash.matches(blob) && paths.put(path, blob) == null)
      }
      require(paths.size in 1..5000)
      val prior = old?.rows.orEmpty().associateBy { it.path }
      val rows = mutableMapOf<String, Row>()
      val changed = paths.filter { (path, sha) ->
        val row = prior[path]
        if (row != null && row.blob == sha) rows[path] = row
        row?.blob != sha
      }
      if (changed.isNotEmpty()) fetch(rev, changed) { path, bytes ->
        val sha = changed.getValue(path)
        verifyBlob(sha, bytes)
        val details = try { metadata(JmpPatch.parse(bytes)) } catch (_: JmpPatch.Invalid) { null }
        rows[path] = Row(path, sha, details)
      }
      require(rows.size == paths.size)
      return JmpIndex(rev, now, paths.keys.map { rows.getValue(it) })
    }
  }
}
