package com.rfandango.haku_x.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.xml.parsers.SAXParserFactory
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

internal interface CloudSaveFolder {
  fun names(): Set<String>
  fun names(gameKey: String?, slot: Int?): Set<String> = names()
  fun download(name: String, target: File)
  fun publish(stem: String, archive: File, marker: ByteArray = cloudMarker)
  fun publishSave(stem: String, archive: File, gameKey: String, slot: Int, title: String?, savedAt: Long,
    marker: ByteArray = cloudMarker) = publish(stem, archive, marker)
  fun readSmall(name: String, limit: Long): ByteArray
  fun preview(name: String): ByteArray = readSmall(name, SlotArchive.MAX_PREVIEW_BYTES)
}

internal val cloudMarker = "BoxForever slot archive\n".toByteArray()

internal class AndroidSaveFolder(private val resolver: ContentResolver, tree: Uri) : CloudSaveFolder {
  private val treeId = DocumentsContract.getTreeDocumentId(tree)
  private val document = DocumentsContract.buildDocumentUriUsingTree(tree, treeId)
  private val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId)
  private val documents = HashMap<String, Uri>()

  override fun names(): Set<String> {
    documents.clear()
    checkNotNull(resolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID),
      null, null, null)) { "The selected folder is unavailable" }.use {
      check(!it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "The selected folder is still loading" }
      while (it.moveToNext()) documents[it.getString(0)] = DocumentsContract.buildDocumentUriUsingTree(document, it.getString(1))
    }
    return documents.keys
  }

  override fun download(name: String, target: File) {
    checkNotNull(resolver.openInputStream(documents.getValue(name))).use { SlotArchive.copyArchive(it, target) }
  }

  override fun readSmall(name: String, limit: Long): ByteArray =
    checkNotNull(resolver.openInputStream(documents.getValue(name))).use { it.readCloudBytes(limit) }

  override fun publish(stem: String, archive: File, marker: ByteArray) {
    val zip = create("$stem.zip", "application/zip")
    var ready: Uri? = null
    var preview: Uri? = null
    try {
      checkNotNull(resolver.openOutputStream(zip, "w")).use { output -> archive.inputStream().use { it.copyTo(output) } }
      runCatching {
        SlotArchive.preview(archive)?.let { data ->
          preview = create("$stem.preview.jpg", "image/jpeg")
          checkNotNull(resolver.openOutputStream(checkNotNull(preview), "w")).use { it.write(data) }
        }
      }.onFailure { preview?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }; preview = null }
      ready = create("$stem.ready.txt", "text/plain")
      checkNotNull(resolver.openOutputStream(ready, "w")).use { it.write(marker) }
    } catch (error: Exception) {
      for (file in listOfNotNull(ready, preview)) runCatching { DocumentsContract.deleteDocument(resolver, file) }
      runCatching { DocumentsContract.deleteDocument(resolver, zip) }
      throw error
    }
  }

  private fun create(name: String, type: String): Uri {
    val uri = checkNotNull(DocumentsContract.createDocument(resolver, document, type, name))
    try {
      checkNotNull(resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)).use {
        check(it.moveToFirst() && it.getString(0) == name) { "The provider changed the cloud save filename" }
      }
    } catch (error: Exception) {
      runCatching { DocumentsContract.deleteDocument(resolver, uri) }
      throw error
    }
    return uri
  }
}

internal class WebDavSaveFolder(
  private val url: HttpUrl,
  username: String,
  password: String,
) : CloudSaveFolder {
  private val authorization = Credentials.basic(username, password, Charsets.UTF_8)

  override fun names(): Set<String> =
    request("PROPFIND", url, properties.toRequestBody(xml), depth = "1").use { response ->
      check(response.code == 207) { "WebDAV folder listing failed (HTTP ${response.code})" }
      val result = LinkedHashSet<String>()
      val reader = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://xml.org/sax/features/external-general-entities", false)
        setFeature("http://xml.org/sax/features/external-parameter-entities", false)
      }.newSAXParser()
      val base = url.pathSegments.dropLast(1)
      val handler = object : DefaultHandler() {
        private val href = StringBuilder()
        private var inHref = false

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
          if (uri == "DAV:" && localName == "href") {
            href.clear()
            inHref = true
          }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
          if (inHref) {
            require(href.length + length <= 8192)
            href.append(ch, start, length)
          }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
          if (uri != "DAV:" || localName != "href") return
          inHref = false
          val child = url.resolve(href.toString().trim()) ?: return
          if (child.scheme == url.scheme && child.host == url.host && child.port == url.port &&
            child.pathSegments.dropLast(1) == base) {
            val filename = child.pathSegments.last()
            if (filename.startsWith("BF-") && filename.length <= 250) {
              require(result.size < 100_000)
              result.add(filename)
            }
          }
        }
      }
      val body = checkNotNull(response.body)
      // WebDAV listings contain only metadata. Bound the XML size before parsing.
      val source = body.source()
      require(!source.request(16L * 1024 * 1024)) { "The WebDAV folder has too many files" }
      source.inputStream().use { reader.parse(it, handler) }
      result
    }

  override fun download(name: String, target: File) {
    request("GET", child(name)).use {
      if (!it.isSuccessful) throw IOException("WebDAV download failed (HTTP ${it.code})")
      checkNotNull(it.body).byteStream().use { input -> SlotArchive.copyArchive(input, target) }
    }
  }

  override fun readSmall(name: String, limit: Long): ByteArray = request("GET", child(name)).use {
    if (!it.isSuccessful) throw IOException("WebDAV download failed (HTTP ${it.code})")
    val source = checkNotNull(it.body).source()
    check(!source.request(limit + 1)) { "Cloud attachment exceeds the size limit" }
    source.readByteArray()
  }

  override fun publish(stem: String, archive: File, marker: ByteArray) {
    val zip = child("$stem.zip")
    put(zip, archive.asRequestBody(zipType))
    runCatching { SlotArchive.preview(archive)?.let { put(child("$stem.preview.jpg"), it.toRequestBody(jpegType)) } }
    // The marker follows the successful PUT acknowledgement for the complete archive.
    // If the second request fails, an unmarked upload is harmless and ignored.
    put(child("$stem.ready.txt"), marker.toRequestBody(textType))
  }

  private fun child(name: String) = url.newBuilder().setPathSegment(url.pathSize - 1, name).build()

  private fun put(target: HttpUrl, body: RequestBody) {
    request("PUT", target, body).use {
      if (!it.isSuccessful) throw IOException("WebDAV upload failed (HTTP ${it.code})")
    }
  }

  private fun request(method: String, target: HttpUrl, body: RequestBody? = null, depth: String? = null): Response {
    val request = Request.Builder().url(target).method(method, body).header("Authorization", authorization)
    depth?.let { request.header("Depth", it) }
    if (method == "PUT") request.header("If-None-Match", "*")
    return client.newCall(request.build()).execute()
  }

  companion object {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
      .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS).callTimeout(10, TimeUnit.MINUTES).build()
    private val xml = "application/xml; charset=utf-8".toMediaType()
    private val zipType = "application/zip".toMediaType()
    private val jpegType = "image/jpeg".toMediaType()
    private val textType = "text/plain; charset=utf-8".toMediaType()
    private const val properties = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

    fun endpoint(address: String): HttpUrl {
      val url = address.trim().toHttpUrl()
      require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
      return if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
    }
  }
}

private fun InputStream.readCloudBytes(limit: Long): ByteArray {
  val result = java.io.ByteArrayOutputStream()
  val buffer = ByteArray(8192)
  while (true) {
    val read = read(buffer)
    if (read < 0) return result.toByteArray()
    check(result.size() + read <= limit) { "Cloud attachment exceeds the size limit" }
    result.write(buffer, 0, read)
  }
}
