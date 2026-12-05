package com.rfandango.haku_x.data

import java.io.EOFException
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** One XISO from a TLS Range server or an HTTP Range server on a private IPv4 address. */
internal class HttpRangeImage(private val uri: URI) : ReadAheadImageStream {
  private val etag: String
  override val version: NetworkImageVersion

  init {
    request(0, 0).execute().use { probe ->
      val total = checkedRange(probe, 0, 0)
      etag = probe.header("ETag")?.takeIf { it.length >= 2 && it.startsWith('"') && it.endsWith('"') }
        ?: throw NetworkImageProtocolError()
      readBody(probe, ByteArray(1))
      version = NetworkImageVersion(total, etag)
    }
  }

  override fun read(offset: Long, target: ByteArray) {
    if (target.isNotEmpty()) range(offset, target).read(target.size) {}
  }

  override fun range(offset: Long, target: ByteArray): NetworkImageRange {
    require(target.isNotEmpty())
    val end = offset + target.size - 1
    val call = request(offset, end, etag)
    return object : NetworkImageRange {
      override fun read(blockSize: Int, onBlock: (Int) -> Unit) = call.execute().use { response ->
        val total = checkedRange(response, offset, end, conditional = true)
        if (total != version.size || response.header("ETag") != etag) throw NetworkImageChanged()
        readBody(response, target, blockSize, onBlock)
      }

      override fun cancel() = call.cancel()
    }
  }

  private fun request(first: Long, last: Long, ifRange: String? = null): Call {
    val request = Request.Builder().url(uri.toASCIIString()).header("Accept-Encoding", "identity")
      .header("Range", "bytes=$first-$last")
    ifRange?.let { request.header("If-Range", it) }
    return CLIENT.newCall(request.build())
  }

  private fun checkedRange(response: Response, first: Long, last: Long, conditional: Boolean = false): Long {
    val status = response.code
    if (conditional && status in listOf(200, 412, 416)) {
      throw NetworkImageChanged()
    }
    if (status == 408 || status in 500..599) throw IOException("Range server unavailable")
    if (status != 206) throw NetworkImageProtocolError()
    val encoding = response.header("Content-Encoding")
    if (encoding != null && !encoding.equals("identity", true)) throw NetworkImageProtocolError()
    val range = response.header("Content-Range")?.let(CONTENT_RANGE::matchEntire)
      ?: throw NetworkImageProtocolError()
    val (start, end, length) = range.destructured
    val total = length.toLongOrNull() ?: throw NetworkImageProtocolError()
    if (start.toLongOrNull() != first || end.toLongOrNull() != last || total <= last) {
      throw NetworkImageProtocolError()
    }
    val declared = response.header("Content-Length")
    if (declared != null && declared.toLongOrNull() != last - first + 1) throw NetworkImageProtocolError()
    return total
  }

  private fun readBody(response: Response, target: ByteArray, blockSize: Int = target.size,
    onBlock: (Int) -> Unit = {}) {
    val body = response.body ?: throw NetworkImageProtocolError()
    body.byteStream().use { input ->
      var read = 0
      while (read < target.size) {
        val end = read + minOf(blockSize, target.size - read)
        while (read < end) {
          val count = input.read(target, read, end - read)
          if (count <= 0) throw EOFException("Incomplete range")
          read += count
        }
        if (end < target.size) onBlock(end)
      }
      if (input.read() != -1) throw NetworkImageProtocolError()
      onBlock(read)
    }
  }

  override fun close() = Unit

  companion object {
    private val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    internal val CLIENT = OkHttpClient.Builder()
      .proxy(Proxy.NO_PROXY)
      .followRedirects(false)
      .followSslRedirects(false)
      .retryOnConnectionFailure(false)
      .connectTimeout(2_500, TimeUnit.MILLISECONDS)
      .readTimeout(2_500, TimeUnit.MILLISECONDS)
      .callTimeout(3_500, TimeUnit.MILLISECONDS)
      .build()

    fun localUrl(uri: URI): Boolean {
      if (uri.scheme != "http" || uri.userInfo != null || uri.fragment != null || uri.query != null ||
        uri.host == null || uri.port != -1 && uri.port !in 1..65535) return false
      val ip = uri.host.split('.')
      if (ip.size != 4 || ip.any { it.toIntOrNull()?.let { n -> n in 0..255 && n.toString() == it } != true }) {
        return false
      }
      val (first, second) = ip.map(String::toInt)
      return first in setOf(10, 127) || first == 172 && second in 16..31 || first == 192 && second == 168
    }
  }
}
