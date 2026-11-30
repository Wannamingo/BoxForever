package com.rfandango.haku_x.data

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal enum class CloudDrive { GOOGLE, YANDEX }

internal data class DriveDirectory(val id: String, val name: String)

internal class DriveSignInRequired : IOException("Connect the cloud account again")
private class CloudHttpFailure(val status: Int) : IOException("Cloud request failed (HTTP $status)")

private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
  .connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS)
  .writeTimeout(40, TimeUnit.SECONDS).callTimeout(15, TimeUnit.MINUTES).build()
private val yandexTransferClient = client.newBuilder().protocols(listOf(Protocol.HTTP_1_1))
  .readTimeout(55, TimeUnit.SECONDS).writeTimeout(25, TimeUnit.SECONDS)
  .eventListener(object : EventListener() {
    override fun dnsStart(call: Call, domainName: String) { call.phase("resolving server") }
    override fun secureConnectStart(call: Call) { call.phase("TLS handshake") }
    override fun requestHeadersStart(call: Call) { call.phase("sending request") }
    override fun requestBodyStart(call: Call) { call.phase("sending file") }
    override fun requestBodyEnd(call: Call, byteCount: Long) {
      call.request().tag(TransferPhase::class.java)?.bodySent = true
      call.phase("waiting for upload confirmation")
    }
    override fun responseHeadersEnd(call: Call, response: Response) { call.phase("receiving response") }
  }).build()
private val json = "application/json; charset=utf-8".toMediaType()
private val zip = "application/zip".toMediaType()
private val text = "text/plain; charset=utf-8".toMediaType()
private val emptyBody = ByteArray(0).toRequestBody()
private val markerBytes = "BoxForever slot archive\n".toByteArray()
private val marker = markerBytes.toRequestBody(text)
private val markerSha by lazy {
  java.security.MessageDigest.getInstance("SHA-256").digest(markerBytes).joinToString("") { "%02x".format(it) }
}
private class TransferPhase(@Volatile var current: String = "connecting", @Volatile var bodySent: Boolean = false)
private fun Call.phase(value: String) { request().tag(TransferPhase::class.java)?.current = value }

private class CloudNetworkFailure(val retryable: Boolean, val bodySent: Boolean, stage: String, kind: String) :
  IOException("$stage failed ($kind)")

private fun call(url: HttpUrl, method: String = "GET", body: RequestBody? = null,
  authorization: String? = null, transport: OkHttpClient = client, stage: String = "Cloud API"): Response {
  val request = Request.Builder().url(url).method(method, body)
  val phase = TransferPhase().takeIf { transport === yandexTransferClient }
  phase?.let { request.tag(TransferPhase::class.java, it) }
  authorization?.let { request.header("Authorization", it) }
  return try {
    transport.newCall(request.build()).execute()
  } catch (error: IOException) {
    // Presigned download and upload addresses must not appear in logs or UI.
    throw CloudNetworkFailure(
      error is InterruptedIOException || error is SocketException || error is UnknownHostException,
      phase?.bodySent == true,
      stage + (phase?.let { " while ${it.current}" } ?: ""), error.javaClass.simpleName)
  }
}

private fun Response.requireSuccess() {
  if (code == 401) throw DriveSignInRequired()
  if (!isSuccessful) throw CloudHttpFailure(code)
}

private fun Response.json(): JSONObject = use {
  requireSuccess()
  val source = checkNotNull(body).source()
  check(!source.request(8L * 1024 * 1024)) { "Cloud metadata exceeds the size limit" }
  JSONObject(source.readUtf8())
}

private fun Response.readPreview(): ByteArray = use {
  requireSuccess()
  val source = checkNotNull(body).source()
  check(!source.request(SlotArchive.MAX_PREVIEW_BYTES + 1)) { "Cloud preview exceeds the size limit" }
  source.readByteArray()
}

internal class GoogleDriveFolder(token: String, private val directory: String = ROOT,
  private val transport: OkHttpClient = client) : CloudSaveFolder {
  private val auth = "Bearer $token"
  private val api = "https://www.googleapis.com/drive/v3".toHttpUrl()
  private val files = LinkedHashMap<String, String>()
  private val games = HashMap<String, DriveDirectory>()
  private val slots = HashMap<Pair<String, Int>, DriveDirectory>()

  fun account() = request(api.newBuilder().addPathSegment("about")
    .addQueryParameter("fields", "user(permissionId,emailAddress)").build())
    .json().getJSONObject("user")

  fun directories(): List<DriveDirectory> = folderEntries(directory)
    .filter { it.optJSONObject("appProperties")?.has(LAYOUT_PROPERTY) != true && it.canAddChildren() }
    .map(::driveDirectory).filter { validSegment(it.name) }

  fun writableDirectory(id: String): DriveDirectory {
    require(id.matches(fileId))
    val item = request(api.newBuilder().addPathSegment("files").addPathSegment(id)
      .addQueryParameter("fields", "id,name,mimeType,appProperties,capabilities(canAddChildren)").build()).json()
    check(item.optString("mimeType") == FOLDER_TYPE && item.canAddChildren() &&
      item.optJSONObject("appProperties")?.has(LAYOUT_PROPERTY) != true) { "The folder cannot be used for cloud saves" }
    return driveDirectory(item)
  }

  fun createDirectory(): DriveDirectory {
    val existing = list("mimeType = '$FOLDER_TYPE' and " +
      "appProperties has { key='boxForeverSaves' and value='1' }").filter { it.canAddChildren() }
    check(existing.size <= 1) { "Select one of the BoxForever folders" }
    return existing.singleOrNull()?.let(::driveDirectory)
      ?: makeDirectory(ROOT, DEFAULT_FOLDER, JSONObject().put("boxForeverSaves", "1"))
  }

  fun createDirectory(name: String): DriveDirectory = ensureDirectory(directory, name)

  override fun names(): Set<String> = names(null, null)

  override fun names(gameKey: String?, slot: Int?): Set<String> {
    files.clear()
    games.clear()
    slots.clear()
    val rootItems = list(parentQuery(directory))
    addFiles(rootItems, "")
    for (game in folders(rootItems)) {
      val (_, key) = CloudSaveLayout.game(game.name) ?: continue
      if (gameKey != null && !key.equals(gameKey, ignoreCase = true)) continue
      games.putIfAbsent(key.uppercase(java.util.Locale.ROOT), game)
      for (child in folders(folderEntries(game.id))) {
        val number = CloudSaveLayout.slot(child.name) ?: continue
        if (slot != null && number != slot) continue
        slots.putIfAbsent(game.id to number, child)
        addFiles(list(parentQuery(child.id)), "${game.name}/${child.name}/")
      }
    }
    return files.keys
  }

  private fun addFiles(items: List<JSONObject>, prefix: String) {
    val siblings = items.asSequence().filter { it.optString("mimeType") != FOLDER_TYPE }
      .map { it.getString("name") to it.getString("id") }
      .filter { (name, _) -> validSegment(name) && CloudSaveLayout.technicalName(name).startsWith("BF-") }
      .sortedByDescending { it.second }.toMap()
    for ((archive, id) in siblings) {
      if (!archive.endsWith(".zip")) continue
      val stem = archive.removeSuffix(".zip")
      val marker = "$stem.ready.txt"
      val preview = "$stem.preview.jpg"
      // Drive permits duplicate folder names. Pair each archive with artifacts from its own folder.
      if (prefix + archive in files && (marker !in siblings || prefix + marker in files)) continue
      files[prefix + archive] = id
      siblings[marker]?.let { files[prefix + marker] = it }
      files.remove(prefix + preview)
      siblings[preview]?.let { files[prefix + preview] = it }
    }
    check(files.size <= 100_000) { "Google Drive listing exceeds the limit" }
  }

  override fun download(name: String, target: File) = download(name).use { response ->
    response.requireSuccess()
    checkNotNull(response.body).byteStream().use { SlotArchive.copyArchive(it, target) }
  }

  override fun preview(name: String): ByteArray = download(name).readPreview()

  private fun download(name: String): Response =
    request(api.newBuilder().addPathSegment("files").addPathSegment(files.getValue(name))
      .addQueryParameter("alt", "media").build())

  override fun publishSave(stem: String, archive: File, gameKey: String, slot: Int, title: String?, savedAt: Long) {
    val key = gameKey.uppercase(java.util.Locale.ROOT)
    val game = games.getOrPut(key) { ensureDirectory(directory, CloudSaveLayout.gameDirectory(title, key), "game") }
    val child = slots.getOrPut(game.id to slot) { ensureDirectory(game.id, CloudSaveLayout.slotDirectory(slot), "slot") }
    publish(child.id, CloudSaveLayout.archiveStem(stem, savedAt), archive, withPreview = true)
  }

  override fun publish(stem: String, archive: File) = publish(directory, stem, archive, withPreview = false)

  private fun publish(parent: String, stem: String, archive: File, withPreview: Boolean) {
    upload(parent, "$stem.zip", archive.asRequestBody(zip))
    if (withPreview) runCatching {
      SlotArchive.preview(archive)?.let { upload(parent, "$stem.preview.jpg", it.toRequestBody(jpeg)) }
    }.onFailure { android.util.Log.w("hakuX-cloud-saves", "Google Drive preview could not be published") }
    upload(parent, "$stem.ready.txt", marker)
  }

  private fun folderEntries(parent: String): List<JSONObject> =
    list("${parentQuery(parent)} and mimeType = '$FOLDER_TYPE'")

  private fun folders(items: List<JSONObject>): List<DriveDirectory> = items.asSequence()
    .filter { it.optString("mimeType") == FOLDER_TYPE }.map(::driveDirectory)
    .filter { validSegment(it.name) }.sortedWith(compareBy({ it.name }, { it.id })).toList()

  private fun driveDirectory(item: JSONObject) = DriveDirectory(item.getString("id"), item.getString("name"))
  private fun JSONObject.canAddChildren() = optJSONObject("capabilities")?.optBoolean("canAddChildren") == true

  private fun ensureDirectory(parent: String, name: String, layout: String? = null): DriveDirectory {
    require(validSegment(name))
    val matching = folderEntries(parent).firstOrNull {
      it.getString("name") == name && it.canAddChildren() &&
        (layout != null || it.optJSONObject("appProperties")?.has(LAYOUT_PROPERTY) != true)
    }
    return matching?.let(::driveDirectory)
      ?: makeDirectory(parent, name, layout?.let { JSONObject().put(LAYOUT_PROPERTY, it) })
  }

  private fun makeDirectory(parent: String, name: String, properties: JSONObject?): DriveDirectory {
    val body = JSONObject().put("name", name).put("mimeType", FOLDER_TYPE).put("parents", JSONArray().put(parent))
    if (properties != null) body.put("appProperties", properties)
    return driveDirectory(request(api.newBuilder().addPathSegment("files")
      .addQueryParameter("fields", "id,name").build(), "POST", body.toString().toRequestBody(json)).json())
  }

  private fun parentQuery(parent: String): String {
    require(parent.matches(fileId))
    return "'$parent' in parents"
  }

  private fun list(query: String): List<JSONObject> {
    val found = ArrayList<JSONObject>()
    val pages = HashSet<String>()
    var page: String? = null
    do {
      val url = api.newBuilder().addPathSegment("files").addQueryParameter("q", "trashed = false and $query")
        .addQueryParameter("fields", "nextPageToken,incompleteSearch,files(id,name,mimeType,appProperties,capabilities(canAddChildren))")
        .addQueryParameter("pageSize", "1000")
      page?.let { url.addQueryParameter("pageToken", it) }
      val response = request(url.build()).json()
      check(!response.optBoolean("incompleteSearch")) { "Google Drive returned an incomplete listing" }
      found.addAll(response.getJSONArray("files").objects())
      val next = response.optString("nextPageToken").takeIf(String::isNotEmpty)
      check(found.size <= 100_000 && (next == null || pages.add(next))) { "Google Drive listing exceeds the limit" }
      page = next
    } while (page != null)
    return found
  }

  private fun upload(parent: String, name: String, data: RequestBody) {
    val metadata = JSONObject().put("name", name).put("parents", JSONArray().put(parent))
    val url = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable".toHttpUrl()
    val session = request(url, "POST", metadata.toString().toRequestBody(json)).use { response ->
      response.requireSuccess()
      checkNotNull(response.header("Location")).toHttpUrl().also {
        requireTrustedUrl(it)
        require(it.host == "www.googleapis.com" || it.host == "upload.googleapis.com")
      }
    }
    request(session, "PUT", data).use { it.requireSuccess() }
  }

  private fun request(url: HttpUrl, method: String = "GET", body: RequestBody? = null) =
    call(url, method, body, auth, transport)

  companion object {
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val FOLDER_TYPE = "application/vnd.google-apps.folder"
    const val ROOT = "root"
    private const val LAYOUT_PROPERTY = "boxForeverSaveLayout"
    private val fileId = Regex("[A-Za-z0-9_-]{1,256}")
  }
}

internal class YandexDriveFolder(private val token: String, folder: String = "app:/") : CloudSaveFolder {
  private val auth = "OAuth $token"
  private val api = "https://cloud-api.yandex.net/v1/disk/resources".toHttpUrl()
  val path = canonicalYandexPath(folder)
  val root = path.substringBefore(":/") + ":/"
  private val gameDirectories = HashMap<String, String>()
  private val preparedDirectories = HashSet<String>()

  fun preferredRoot(): String = try {
    check(metadata("disk:/", "type").getString("type") == "dir")
    "disk:/"
  } catch (error: CloudHttpFailure) {
    if (error.status != 403 && error.status != 404) throw error
    "app:/"
  }

  fun identity(): String = metadata(root, "resource_id").getString("resource_id").also {
    require(it.isNotBlank())
  }

  fun requireDirectory() {
    check(metadata(path, "type").getString("type") == "dir")
  }

  fun directories(): List<DriveDirectory> = entries().filter { it.getString("type") == "dir" }
    .map { it.getString("name") }.filter(::validSegment).map { DriveDirectory(child(it), it) }

  fun createDirectory(): DriveDirectory {
    val name = if (root == "disk:/") "BoxForever" else DEFAULT_FOLDER
    return YandexDriveFolder(token, root).createDirectory(name)
  }

  fun createDirectory(name: String): DriveDirectory {
    val target = child(name)
    val url = api.newBuilder().addQueryParameter("path", target).build()
    call(url, "PUT", emptyBody, auth).use {
      if (it.code != 409) it.requireSuccess()
    }
    check(metadata(target, "type").getString("type") == "dir")
    return DriveDirectory(target, name)
  }

  override fun names(): Set<String> = names(null, null)

  override fun names(gameKey: String?, slot: Int?): Set<String> {
    val entries = entries()
    val found = LinkedHashSet<String>()
    fun addFiles(items: List<JSONObject>, prefix: String) {
      for (item in items) {
        val name = item.getString("name")
        if (item.getString("type") == "file" && CloudSaveLayout.technicalName(name).startsWith("BF-") && validSegment(name))
          found.add(prefix + name)
      }
      check(found.size <= 100_000) { "Yandex Disk listing exceeds the limit" }
    }
    addFiles(entries, "")
    for (gameDir in folderNames(entries).sorted()) {
      val (_, key) = CloudSaveLayout.game(gameDir) ?: continue
      if (gameKey != null && !gameKey.equals(key, ignoreCase = true)) continue
      gameDirectories.putIfAbsent(key.uppercase(java.util.Locale.ROOT), gameDir)
      val parent = child(gameDir)
      for (slotDir in folderNames(entries(parent))) {
        val number = CloudSaveLayout.slot(slotDir) ?: continue
        if (slot != null && slot != number) continue
        val leaf = "$parent/$slotDir"
        preparedDirectories.add(leaf)
        addFiles(entries(leaf), "$gameDir/$slotDir/")
      }
    }
    return found
  }

  override fun download(name: String, target: File) =
    transferFile("download", name, "GET").use { response ->
      response.requireSuccess()
      checkNotNull(response.body).byteStream().use { SlotArchive.copyArchive(it, target) }
    }

  override fun publish(stem: String, archive: File) {
    upload("$stem.zip", archive.asRequestBody(zip)) { SlotArchive.digest(archive) }
    upload("$stem.ready.txt", marker) { markerSha }
  }

  override fun publishSave(stem: String, archive: File, gameKey: String, slot: Int, title: String?, savedAt: Long) {
    val key = gameKey.uppercase(java.util.Locale.ROOT)
    val game = gameDirectories.getOrPut(key) { createDirectory(CloudSaveLayout.gameDirectory(title, key)).name }
    val slotName = CloudSaveLayout.slotDirectory(slot)
    val gamePath = child(game)
    val slotPath = "$gamePath/$slotName"
    if (slotPath !in preparedDirectories) {
      YandexDriveFolder(token, gamePath).createDirectory(slotName)
      preparedDirectories.add(slotPath)
    }
    val prefix = "$game/$slotName/${CloudSaveLayout.archiveStem(stem, savedAt)}"
    upload("$prefix.zip", archive.asRequestBody(zip)) { SlotArchive.digest(archive) }
    runCatching {
      SlotArchive.preview(archive)?.let { frame ->
        upload("$prefix.preview.jpg", frame.toRequestBody(jpeg)) { sha256(frame) }
      }
    }.onFailure { android.util.Log.w("hakuX-cloud-saves", "Yandex Disk preview could not be published") }
    upload("$prefix.ready.txt", marker) { markerSha }
  }

  override fun preview(name: String): ByteArray = transferFile("download", name, "GET").readPreview()

  fun verifyConnection(temp: File) {
    val folder = createDirectory("BoxForever-test-${UUID.randomUUID()}")
    val probe = YandexDriveFolder(token, folder.id)
    val key = "FA000001.1"
    val title = "BoxForever connection test"
    val time = System.currentTimeMillis()
    val slot = SaveStateStore.CLOUD_SLOT
    val thumbnail = java.io.ByteArrayOutputStream().also { bytes ->
      val bitmap = android.graphics.Bitmap.createBitmap(16, 12, android.graphics.Bitmap.Config.ARGB_8888)
      try {
        bitmap.eraseColor(0xff375c47.toInt())
        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bytes))
      } finally {
        bitmap.recycle()
      }
    }.toByteArray()
    val payload = ByteArray(256 * 1024)
    val random = java.security.SecureRandom()
    try {
      java.util.zip.ZipOutputStream(temp.outputStream().buffered()).use { stream ->
        stream.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
        stream.putNextEntry(java.util.zip.ZipEntry("probe.bin"))
        repeat(80) {
          random.nextBytes(payload)
          stream.write(payload)
        }
        stream.closeEntry()
        stream.putNextEntry(java.util.zip.ZipEntry("frame.jpg"))
        stream.write(thumbnail)
        stream.closeEntry()
      }
      val expected = SlotArchive.digest(temp)
      val stem = "BF-$key-$slot-$time-$expected-0-${expected.takeLast(32)}"
      val prefix = listOf(CloudSaveLayout.gameDirectory(title, key), CloudSaveLayout.slotDirectory(slot),
        CloudSaveLayout.archiveStem(stem, time)).joinToString("/")
      probe.publishSave(stem, temp, key, slot, title, time)
      val names = probe.names(key, slot)
      check(setOf("$prefix.zip", "$prefix.ready.txt", "$prefix.preview.jpg").all(names::contains)) {
        "Yandex Disk did not list the archive, confirmation and preview"
      }
      probe.download("$prefix.zip", temp)
      check(SlotArchive.digest(temp) == expected) { "Yandex Disk returned different test data" }
      check(probe.preview("$prefix.preview.jpg").contentEquals(thumbnail)) { "Yandex Disk returned a different preview" }
    } finally {
      val cleanup = api.newBuilder().addQueryParameter("path", folder.id).build()
      runCatching {
        call(cleanup, "DELETE", authorization = auth).use { if (it.code != 404) it.requireSuccess() }
      }.onFailure { android.util.Log.w("hakuX-cloud-saves", "Yandex Disk test folder cleanup deferred") }
    }
  }

  private fun folderNames(items: List<JSONObject>): List<String> =
    items.filter { it.getString("type") == "dir" }.map { it.getString("name") }.filter(::validSegment)

  private fun entries(at: String = path): List<JSONObject> {
    val result = ArrayList<JSONObject>()
    do {
      val url = api.newBuilder().addQueryParameter("path", at).addQueryParameter("limit", "1000")
        .addQueryParameter("offset", result.size.toString())
        .addQueryParameter("fields", "_embedded.total,_embedded.items.name,_embedded.items.type").build()
      val page = call(url, authorization = auth).json().getJSONObject("_embedded")
      val items = page.getJSONArray("items").objects()
      result.addAll(items)
      val total = page.getInt("total")
      check(total <= 100_000 && (items.isNotEmpty() || result.size >= total)) { "Yandex Disk listing exceeds the limit" }
    } while (result.size < total)
    return result
  }

  private fun metadata(resource: String, fields: String) =
    call(api.newBuilder().addQueryParameter("path", resource).addQueryParameter("fields", fields).build(),
      authorization = auth).json()

  private fun child(name: String): String {
    require(validSegment(name))
    return "${path.trimEnd('/')}/$name"
  }

  private fun transferLink(operation: String, name: String): HttpUrl {
    val segments = name.split("/")
    require(segments.size in 1..3 && segments.all(::validSegment))
    val url = api.newBuilder().addPathSegment(operation).addQueryParameter("path", path.trimEnd('/') + "/" + name)
    if (operation == "upload") url.addQueryParameter("overwrite", "false")
    return call(url.build(), authorization = auth).json().getString("href").toHttpUrl()
  }

  private fun transferFile(operation: String, name: String, method: String, data: RequestBody? = null): Response {
    val link = transferLink(operation, name)
    return try {
      transfer(method, link, data)
    } catch (error: CloudNetworkFailure) {
      if (!error.retryable) throw error
      transfer(method, transferLink(operation, name), data)
    }
  }

  private fun upload(name: String, data: RequestBody, checksum: () -> String) {
    val localHash by lazy(checksum)
    for (attempt in 0..1) {
      try {
        transfer("PUT", transferLink("upload", name), data).use { it.requireSuccess() }
        return
      } catch (error: IOException) {
        val alreadyExists = error is CloudHttpFailure && error.status == 409
        val network = error as? CloudNetworkFailure
        if (!alreadyExists && network?.retryable != true) throw error
        if (alreadyExists || network?.bodySent == true) {
          // A completed PUT can time out before the Disk returns its acknowledgement.
          val resource = path.trimEnd('/') + "/" + name
          for (delay in listOf(0L, 2_000L, 5_000L)) {
            if (delay > 0) Thread.sleep(delay)
            val remote = runCatching { metadata(resource, "size,sha256") }.getOrNull()
            if (remote != null && remote.optLong("size", -1) == data.contentLength() &&
              remote.optString("sha256").equals(localHash, ignoreCase = true)) {
              android.util.Log.i("hakuX-cloud-saves", "Yandex Disk upload confirmed by server size and SHA-256")
              return
            }
          }
        }
        if (alreadyExists || attempt == 1) throw error
      }
    }
  }

  private fun transfer(method: String, first: HttpUrl, data: RequestBody? = null): Response {
    var url = first
    repeat(4) {
      requireTrustedUrl(url)
      require(yandexTransferHost(url.host))
      val stage = if (method == "PUT") "Yandex Disk upload" else "Yandex Disk download"
      android.util.Log.d("hakuX-cloud-saves", "$stage via ${url.host}")
      val response = call(url, method, data, transport = yandexTransferClient, stage = stage)
      if (method != "GET" || !response.isRedirect) return response
      url = response.use { checkNotNull(url.resolve(checkNotNull(it.header("Location")))) }
    }
    throw IOException("Too many Yandex Disk redirects")
  }
}

internal fun canonicalYandexPath(folder: String): String {
  val value = if (folder.startsWith("app:/") || folder.startsWith("disk:/")) folder else "app:/$folder"
  val root = value.substringBefore(":/") + ":/"
  val relative = value.removePrefix(root)
  require(relative.isEmpty() || relative.split('/').all(::validSegment))
  return value
}

private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

private val jpeg = "image/jpeg".toMediaType()
private fun sha256(bytes: ByteArray) =
  java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun requireTrustedUrl(url: HttpUrl) {
  require(url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
}

internal fun yandexTransferHost(host: String): Boolean =
  listOf(".yandex.net", ".yandex.ru", ".yandex.com").any(host::endsWith)

internal fun validSegment(name: String): Boolean =
  name.length in 1..250 && name !in setOf(".", "..") && name.none { it in "/\\:" || it.isISOControl() }

private const val DEFAULT_FOLDER = "BoxForever Saves"
