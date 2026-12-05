package com.rfandango.haku_x.data

import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URI

internal class HostAccessDenied : IOException()

internal object BoxForeverHost {
  private val id = Regex("[0-9a-f]{32}")
  private val version = Regex("[0-9a-f]{64}")
  private const val MAX_CATALOG_BYTES = 8L * 1024 * 1024
  private const val MAX_GAMES = 5000

  internal data class Image(val id: String, val name: String, val size: Long, val version: String) {
    val segment: String get() = "$id.xiso"
  }

  fun catalog(folder: NetworkFolder): List<Image> {
    val request = Request.Builder().url(endpoint(folder, "/v1/catalog").toASCIIString()).build()
    return HttpRangeImage.CLIENT.newCall(request).execute().use { response ->
      if (response.code == 403) throw HostAccessDenied()
      if (!response.isSuccessful) throw IOException("Host unavailable")
      val source = response.body?.source() ?: throw NetworkImageProtocolError()
      if (source.request(MAX_CATALOG_BYTES + 1)) throw NetworkImageProtocolError()
      parseCatalog(source.readUtf8())
    }
  }

  internal fun parseCatalog(json: String): List<Image> {
    val catalog = JSONObject(json)
    if (catalog.getInt("version") != 1) throw NetworkImageProtocolError()
    val games = catalog.getJSONArray("games")
    if (games.length() > MAX_GAMES) throw NetworkImageProtocolError()
    val seen = HashSet<String>()
    return List(games.length()) { index ->
      val item = games.getJSONObject(index)
      val key = item.getString("id")
      val name = item.getString("name")
      val size = item.getLong("size")
      val revision = item.getString("version")
      if (!id.matches(key) || !seen.add(key) || !NetworkFolders.validSegment(name) ||
        !NetworkFolders.imageName(name) || size <= 0 || !version.matches(revision)) throw NetworkImageProtocolError()
      Image(key, name, size, revision)
    }
  }

  fun open(folder: NetworkFolder, path: List<String>): HttpRangeImage {
    val segment = path.singleOrNull() ?: throw NetworkImageProtocolError()
    if (!segment.endsWith(".xiso") || !id.matches(segment.removeSuffix(".xiso"))) throw NetworkImageProtocolError()
    return HttpRangeImage(endpoint(folder, "/v1/images/$segment"))
  }

  private fun endpoint(folder: NetworkFolder, route: String): URI {
    require(folder.kind == NetworkFolderKind.HOST)
    return URI(folder.address.toASCIIString() + route)
  }
}
