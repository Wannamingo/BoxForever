package com.rfandango.haku_x.data

import android.accounts.Account

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.KeyStore
import java.util.UUID
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Synchronizes immutable ZIPs in the selected cloud or Android folder. */
internal object CloudSaves {
  private val format = Regex("BF-([0-9A-Fa-f]{8}\\.[0-9]+)-(\\d{1,2})-(\\d{1,16})-([0-9a-f]{64})-(0|[0-9a-f]{64})-([0-9a-f]{32})\\.zip")
  private val choiceFormat = Regex("BF-choice-([0-9A-Fa-f]{8}\\.[0-9]+)-([0-9a-f]{64})-[0-9a-f]{32}\\.zip")
  private val executor = Executors.newSingleThreadExecutor()
  private val changes = MutableStateFlow(0)
  private data class CachedVersion(val identity: Any, val size: Long, val version: SlotArchive.Version)
  private val versions = ConcurrentHashMap<String, CachedVersion>()
  private val knownChoices = android.util.LruCache<String, CloudSlotHistory.Node>(1024)
  val revision = changes.asStateFlow()
  private const val GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

  data class Result(val uploaded: Int = 0, val downloaded: Int = 0, val conflicts: Int = 0, val errors: Int = 0,
    val inProgress: Boolean = false)
  private data class Target(val key: String, val slot: Int) {
    val id get() = "$key/$slot"
  }
  private data class Remote(val header: SlotArchive.Header, val parent: String, val name: String,
    val title: String? = null, val preview: String? = null, val ready: Boolean = true)
  data class CatalogItem(val key: String, val title: String, val slot: Int, val savedAt: Long,
    val archiveName: String, val previewName: String?, val ready: Boolean, val sha: String)
  data class LocalCopy(val version: SlotArchive.Version, val protected: Boolean, val device: String)
  data class GameVersions(val key: String, val title: String, val local: LocalCopy?, val copies: List<CatalogItem>,
    val heads: Set<String>, val active: String?, val conflict: Boolean)
  enum class Choice { LOCAL, CLOUD, FREE_SLOT }
  enum class Decision { APPLIED, BUSY, CHANGED, PROTECTED, NO_FREE_SLOT }
  data class DecisionResult(val decision: Decision, val slot: Int? = null)
  private data class Destination(val folder: CloudSaveFolder, val checkpointKey: String)

  class Catalog internal constructor(val entries: List<GameVersions>, private val folder: CloudSaveFolder,
    internal val settings: String) {
    fun preview(context: Context, item: CatalogItem): ByteArray? =
      item.previewName?.takeIf { configuration(context) == settings }?.let(folder::preview)

    fun device(context: Context, item: CatalogItem): String? {
      if (!item.ready || configuration(context) != settings) return null
      val marker = folder.readSmall(markerName(item.archiveName), 512).toString(Charsets.UTF_8)
      return marker.removePrefix(cloudMarker.toString(Charsets.UTF_8)).takeIf { it != marker && it.isNotEmpty() }
        ?.let { JSONObject(it).optString("device").takeIf { name -> name.length in 1..100 && name.none(Char::isISOControl) } }
    }

    fun localPreview(context: Context, entry: GameVersions): ByteArray? {
      val local = entry.local ?: return null
      val store = SaveStateStore(context, entry.key)
      return store.locked {
        if (localVersion(store) != local.version) null else store.thumb(SaveStateStore.CLOUD_SLOT)
          .takeIf { it.isFile && it.length() in 1..SlotArchive.MAX_PREVIEW_BYTES }?.readBytes()
      }
    }
  }

  data class WebDavLocation(val address: String, val username: String)
  data class DriveLocation(val provider: CloudDrive, val directory: DriveDirectory)
  class GoogleSession(val token: String, val email: String)
  class YandexSession(val token: String, val expiresAt: Long)

  private fun setting(context: Context) = AtomicFile(File(context.filesDir, "cloud-saves-folder"))

  private fun configuration(context: Context): String? =
    runCatching { String(setting(context).readFully(), Charsets.UTF_8) }.getOrNull()
      ?.takeIf { it.isNotEmpty() }

  fun folder(context: Context): Uri? = configuration(context)?.takeUnless { it.startsWith('{') }?.let(Uri::parse)

  fun webDav(context: Context): WebDavLocation? = configuration(context)?.takeIf { it.startsWith('{') }
    ?.let { JSONObject(it) }?.takeIf { !it.has("provider") }
    ?.let { WebDavLocation(it.getString("address"), it.getString("username")) }

  fun drive(context: Context): DriveLocation? = configuration(context)?.takeIf { it.startsWith('{') }
    ?.let { JSONObject(it) }?.takeIf { it.has("provider") }?.let {
      DriveLocation(CloudDrive.valueOf(it.getString("provider")),
        DriveDirectory(it.getString("folderId"), it.getString("folderName")))
    }

  fun googleRequest(account: String? = null, pickFolder: Boolean = false): AuthorizationRequest = AuthorizationRequest.builder()
    .setRequestedScopes(listOf(Scope(GoogleDriveFolder.SCOPE))).apply {
      account?.let { setAccount(Account(it, "com.google")) }
      if (pickFolder) {
        setOptOutIncludingGrantedScopes(true)
        setPrompt(AuthorizationRequest.Prompt.CONSENT)
        addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
        addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_MIMETYPES, GoogleDriveFolder.FOLDER_TYPE)
        addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_ALLOW_FOLDER_SELECTION, "true")
      }
    }.build()

  fun connectDrive(context: Context, provider: CloudDrive, token: String, directory: DriveDirectory,
    expiresAt: Long): DriveLocation {
    val settings = JSONObject().put("provider", provider.name)
      .put("folderId", directory.id).put("folderName", directory.name)
    when (provider) {
      CloudDrive.GOOGLE -> {
        val account = GoogleDriveFolder(token, directory.id).run {
          if (directory.id != GoogleDriveFolder.ROOT) writableDirectory(directory.id)
          account()
        }
        settings.put("accountId", account.getString("permissionId"))
          .put("email", account.getString("emailAddress"))
      }
      CloudDrive.YANDEX -> {
        val disk = YandexDriveFolder(token, directory.id)
        disk.requireDirectory()
        settings.put("accountId", disk.identity()).put("expiresAt", expiresAt)
        encrypt(settings, "token", token, "boxforever-yandex-credentials")
      }
    }
    saveConfiguration(context, settings.toString())
    return DriveLocation(provider, directory)
  }

  fun yandexSession(context: Context): YandexSession {
    val current = configuration(context)?.takeIf { it.startsWith('{') }?.let { JSONObject(it) }
    if (current?.optString("provider") != CloudDrive.YANDEX.name) throw DriveSignInRequired()
    return yandexSession(current)
  }

  fun googleSession(context: Context): GoogleSession {
    val current = configuration(context)?.takeIf { it.startsWith('{') }?.let(::JSONObject)
    if (current?.optString("provider") != CloudDrive.GOOGLE.name) throw DriveSignInRequired()
    return googleSession(context, current)
  }

  fun verifyYandexConnection(context: Context) {
    val session = yandexSession(context)
    val directory = drive(context)?.takeIf { it.provider == CloudDrive.YANDEX }?.directory
      ?: throw DriveSignInRequired()
    val temp = File.createTempFile("yandex-connection-", ".tmp", context.cacheDir)
    try {
      YandexDriveFolder(session.token, directory.id).verifyConnection(temp)
      Log.i("hakuX-cloud-saves", "Yandex Disk connection test: game and slot folders, 20 MiB ZIP, marker and preview passed; SHA-256 matched")
    } catch (error: Exception) {
      Log.w("hakuX-cloud-saves", "Yandex Disk connection test failed", error)
      throw error
    } finally {
      temp.delete()
    }
  }

  fun isConnected(context: Context): Boolean = configuration(context) != null

  fun catalog(context: Context, game: String? = null): Catalog {
    val settings = configuration(context) ?: throw DriveSignInRequired()
    val destination = destination(context, settings)
    val folder = destination.folder
    val titles = localGameTitles(context)
    val names = folder.names(game, SaveStateStore.CLOUD_SLOT)
    val choices = remoteChoices(folder, names, game)
    val copies = remoteArchives(names, includeUnfinished = true)
      .filter { it.header.slot == SaveStateStore.CLOUD_SLOT && (game == null || game.equals(it.header.key, ignoreCase = true)) }
      .sortedWith(compareByDescending<Remote> { it.header.version.time }
        .thenByDescending { it.ready }.thenByDescending { it.preview != null })
      .groupBy { it.header.key.uppercase(Locale.ROOT) }
    val bases = readCheckpoints(context).optJSONObject(destination.checkpointKey)
    val keys = if (game != null) setOf(game) else copies.keys + localTargets(context).map { it.key }
    val entries = keys.map { key ->
      val items = copies[key].orEmpty()
      val graph = graph(items, choices[key].orEmpty())
      val store = SaveStateStore(context, key)
      val local = store.locked {
        localVersion(store)?.let { LocalCopy(it, store.metadata(SaveStateStore.CLOUD_SLOT).isProtected, deviceName(context)) }
      }
      val title = titles[key] ?: items.firstNotNullOfOrNull { it.title?.takeUnless { name -> name == "Xbox" } } ?: key
      // An unfinished retry must never hide a ready archive of the same state.
      val versions = items.sortedByDescending(Remote::ready).distinctBy { it.header.version.sha }
        .sortedByDescending { it.header.version.time }.map { item ->
          val header = item.header
          CatalogItem(key, title, header.slot, header.version.time, item.name, item.preview, item.ready, header.version.sha)
        }
      val base = bases?.optString(Target(key, SaveStateStore.CLOUD_SLOT).id).orEmpty()
      GameVersions(key, title, local, versions, graph.headIds(), graph.latest?.state,
        CloudSlotHistory.next(graph, local?.version?.sha, base) == CloudSlotHistory.Sync.CONFLICT ||
          (local?.protected == true && graph.latest?.let { it.state != local.version.sha } == true))
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it: GameVersions -> it.title })
    return Catalog(entries, folder, settings)
  }

  private fun localGameTitles(context: Context): Map<String, String> {
    val discInfo = DiscInfoCache(context)
    return LibraryCatalog(context).read(AppPrefs(context).gamesFolders.toSet()).mapNotNull { game ->
      val info = discInfo.cached(game) ?: return@mapNotNull null
      GameOverrides.gameKey(info.titleId, info.version, null) to (info.title ?: game.title)
    }.toMap()
  }

  private fun yandexSession(setting: JSONObject): YandexSession {
    val expiry = setting.optLong("expiresAt")
    if (expiry != 0L && expiry <= System.currentTimeMillis()) throw DriveSignInRequired()
    val token = try {
      decrypt(setting, "token", "boxforever-yandex-credentials")
    } catch (_: java.security.GeneralSecurityException) {
      throw DriveSignInRequired()
    }
    return YandexSession(token, expiry)
  }

  fun connect(context: Context, uri: Uri?) {
    if (uri != null) {
      require(DocumentsContract.isTreeUri(uri))
      context.contentResolver.takePersistableUriPermission(uri, GRANTS)
    }
    saveConfiguration(context, uri?.toString().orEmpty())
    // A tree may also be used for games or another export. Preserve its Android grant.
  }

  fun connectWebDav(context: Context, address: String, username: String, password: String): WebDavLocation {
    require(username.isNotBlank() && ':' !in username && password.isNotEmpty())
    val url = WebDavSaveFolder.endpoint(address)
    WebDavSaveFolder(url, username, password).names()
    val settings = JSONObject().put("address", url.toString()).put("username", username)
    encrypt(settings, "password", password, "boxforever-webdav-credentials")
    saveConfiguration(context, settings.toString())
    return WebDavLocation(url.toString(), username)
  }

  private fun encrypt(settings: JSONObject, name: String, secret: String, alias: String) {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(credentialKey(alias, create = true)))
    settings.put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
      .put(name, Base64.encodeToString(cipher.doFinal(secret.toByteArray()), Base64.NO_WRAP))
  }

  private fun decrypt(settings: JSONObject, name: String, alias: String): String {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, checkNotNull(credentialKey(alias, create = false)),
      GCMParameterSpec(128, Base64.decode(settings.getString("iv"), Base64.NO_WRAP)))
    return String(cipher.doFinal(Base64.decode(settings.getString(name), Base64.NO_WRAP)), Charsets.UTF_8)
  }

  private fun credentialKey(alias: String, create: Boolean): SecretKey? {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = store.getKey(alias, null) as? SecretKey
    if (existing != null || !create) return existing
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
      init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    }.generateKey()
  }

  private fun saveConfiguration(context: Context, value: String) {
    val config = setting(context)
    val out = config.startWrite()
    try {
      out.write(value.toByteArray(Charsets.UTF_8))
      config.finishWrite(out)
    } catch (error: Exception) {
      config.failWrite(out)
      throw error
    }
  }

  fun saved(context: Context, store: SaveStateStore, slot: Int, title: String) {
    if (slot != SaveStateStore.CLOUD_SLOT || configuration(context) == null ||
      !SlotArchive.gameKey.matches(store.gameKey)) return
    val app = context.applicationContext
    executor.execute {
      runCatching { sync(app, Target(store.gameKey, slot), title) }
        .onFailure { Log.w("hakuX-cloud-saves", "Cloud upload deferred", it) }
    }
  }

  fun sync(context: Context): Result = sync(context, null)

  private fun googleSession(context: Context, settings: JSONObject): GoogleSession {
    val email = settings.getString("email")
    val result = try {
      Tasks.await(Identity.getAuthorizationClient(context).authorize(googleRequest(email)),
        30, TimeUnit.SECONDS)
    } catch (_: java.util.concurrent.ExecutionException) {
      throw DriveSignInRequired()
    }
    if (result.hasResolution() || GoogleDriveFolder.SCOPE !in result.grantedScopes)
      throw DriveSignInRequired()
    val token = result.accessToken ?: throw DriveSignInRequired()
    if (GoogleDriveFolder(token).account().getString("permissionId") != settings.getString("accountId"))
      throw DriveSignInRequired()
    return GoogleSession(token, email)
  }

  private fun driveFolder(context: Context, provider: CloudDrive, settings: JSONObject): CloudSaveFolder {
    val directory = settings.getString("folderId")
    return when (provider) {
      CloudDrive.GOOGLE -> GoogleDriveFolder(googleSession(context, settings).token, directory)
      CloudDrive.YANDEX -> YandexDriveFolder(yandexSession(settings).token, directory)
    }
  }

  private fun sync(context: Context, uploadOnly: Target?, uploadTitle: String? = null): Result {
    val settings = configuration(context) ?: return Result()
    return withSyncLock(context) {
      if (configuration(context) != settings) Result()
      else synchronize(context, destination(context, settings), settings, uploadOnly, uploadTitle)
    } ?: Result(inProgress = true)
  }

  internal fun <T> withConnectedFolder(context: Context, action: (CloudSaveFolder, String, () -> Boolean) -> T): T? {
    val settings = configuration(context) ?: return null
    return withSyncLock(context) {
      val current = { configuration(context) == settings }
      if (!current()) null else destination(context, settings).let { action(it.folder, it.checkpointKey, current) }
    }
  }

  private fun <T> withSyncLock(context: Context, action: () -> T): T? =
    RandomAccessFile(File(context.filesDir, ".cloud-save-sync.lock"), "rw").use { lock ->
      val handle = try { lock.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
      handle?.use { action() }
    }

  private fun destination(context: Context, settings: String): Destination {
    if (!settings.startsWith('{')) return Destination(AndroidSaveFolder(context.contentResolver, Uri.parse(settings)), settings)
    val json = JSONObject(settings)
    if (json.has("provider")) {
      val provider = CloudDrive.valueOf(json.getString("provider"))
      val directory = json.getString("folderId")
      val key = if (provider == CloudDrive.YANDEX) directory.removePrefix("app:/") else directory
      return Destination(driveFolder(context, provider, json), "${provider.name}|${json.getString("accountId")}|$key")
    }
    val address = json.getString("address")
    val username = json.getString("username")
    val password = decrypt(json, "password", "boxforever-webdav-credentials")
    return Destination(WebDavSaveFolder(WebDavSaveFolder.endpoint(address), username, password), "webdav|$address|$username")
  }

  @Synchronized
  internal fun deviceName(context: Context): String {
    val file = AtomicFile(File(context.filesDir, "cloud-save-device"))
    val id = RandomAccessFile(File(context.filesDir, ".cloud-save-device.lock"), "rw").use { lock ->
      lock.channel.lock().use {
        runCatching { file.readFully().toString(Charsets.UTF_8) }.getOrNull()
          ?.takeIf { it.matches(Regex("[0-9a-f]{6}")) } ?: UUID.randomUUID().toString().take(6).also { value ->
            val out = file.startWrite()
            try { out.write(value.toByteArray()); file.finishWrite(out) }
            catch (error: Exception) { file.failWrite(out); throw error }
          }
      }
    }
    val model = Build.MODEL.filterNot(Char::isISOControl).trim().take(75).ifEmpty { "Android" }
    return "$model · $id"
  }

  private fun markerName(archiveName: String) = archiveName.removeSuffix(".zip") + ".ready.txt"

  private fun remoteArchives(names: Set<String>, includeUnfinished: Boolean = false): List<Remote> = names.mapNotNull { name ->
    val pieces = name.split('/')
    if (pieces.size != 1 && pieces.size != 3) return@mapNotNull null
    val match = format.matchEntire(CloudSaveLayout.technicalName(pieces.last())) ?: return@mapNotNull null
    val stem = name.removeSuffix(".zip")
    val ready = "$stem.ready.txt" in names
    if (!ready && !includeUnfinished) return@mapNotNull null
    val (key, number, timestamp, sha, parent) = match.destructured
    val slot = number.toInt()
    if (slot !in 0..SaveStateStore.QUICK_SLOT) return@mapNotNull null
    val game = if (pieces.size == 3) {
      val gameFolder = CloudSaveLayout.game(pieces[0]) ?: return@mapNotNull null
      if (!gameFolder.second.equals(key, ignoreCase = true) || CloudSaveLayout.slot(pieces[1]) != slot)
        return@mapNotNull null
      gameFolder.first
    } else null
    val version = SlotArchive.Version(sha, timestamp.toLong())
    Remote(SlotArchive.Header(key, slot, version), parent, name, game,
      "$stem.preview.jpg".takeIf { it in names }, ready)
  }

  private fun remoteChoices(folder: CloudSaveFolder, names: Set<String>, game: String?): Map<String, List<CloudSlotHistory.Node>> =
    names.asSequence().mapNotNull { name ->
      val match = choiceFormat.matchEntire(name) ?: return@mapNotNull null
      val (key, id) = match.destructured
      val marker = markerName(name)
      if ((game != null && !game.equals(key, ignoreCase = true)) || marker !in names) return@mapNotNull null
      val cacheKey = "$key:$id"
      var choice = knownChoices.get(cacheKey)
      if (choice == null) {
        val bytes = folder.readSmall(marker, CloudSlotHistory.recordLimit)
        choice = runCatching { CloudSlotHistory.decode(key, id, bytes) }.getOrNull() ?: return@mapNotNull null
        knownChoices.put(cacheKey, choice)
      }
      key.uppercase(Locale.ROOT) to choice
    }.groupBy({ it.first }, { it.second })

  private fun graph(copies: List<Remote>, choices: List<CloudSlotHistory.Node>) = CloudSlotHistory.Graph(
    copies.filter(Remote::ready).map { CloudSlotHistory.Node(it.header.version.sha, it.header.version.sha, setOf(it.parent)) },
    choices,
  )

  private fun localTargets(context: Context) = SaveStateStore.root(context).listFiles().orEmpty().filter {
    it.isDirectory && SlotArchive.gameKey.matches(it.name) && File(it, "slot${SaveStateStore.CLOUD_SLOT}.hxs").isFile
  }.map { Target(it.name, SaveStateStore.CLOUD_SLOT) }

  /** Caller holds the slot lock while hashing or comparing the state to a preview. */
  private fun localVersion(store: SaveStateStore, force: Boolean = false): SlotArchive.Version? {
    val target = Target(store.gameKey, SaveStateStore.CLOUD_SLOT)
    val state = store.state(target.slot)
    if (!state.isFile) {
      versions.remove(target.id)
      return null
    }
    val attrs = Files.readAttributes(state.toPath(), BasicFileAttributes::class.java)
    val modified = attrs.lastModifiedTime()
    val identity = attrs.fileKey()
    val cached = versions[target.id]
    if (!force && identity != null && cached != null && cached.identity == identity && cached.size == attrs.size() &&
      cached.version.time == modified.toMillis()) return cached.version
    val fresh = SlotArchive.version(state, modified)
    if (identity != null) versions[target.id] = CachedVersion(identity, attrs.size(), fresh)
    return fresh
  }

  private fun syncFile(context: Context) = AtomicFile(File(context.filesDir, "cloud-saves-versions.json"))

  private fun readCheckpoints(context: Context): JSONObject =
    runCatching { JSONObject(syncFile(context).readFully().toString(Charsets.UTF_8)) }.getOrElse { JSONObject() }

  private fun writeCheckpoints(context: Context, bases: JSONObject) {
    val checkpoint = syncFile(context)
    val out = checkpoint.startWrite()
    try {
      out.write(bases.toString().toByteArray(Charsets.UTF_8))
      checkpoint.finishWrite(out)
    } catch (error: Exception) {
      checkpoint.failWrite(out)
      throw error
    }
  }

  private fun JSONObject.forDestination(destination: Destination): JSONObject =
    optJSONObject(destination.checkpointKey) ?: JSONObject().also { put(destination.checkpointKey, it) }

  private fun upload(context: Context, folder: CloudSaveFolder, store: SaveStateStore,
    local: SlotArchive.Version, parent: String, title: String?, settings: String) {
    val temp = File.createTempFile("cloud-save-", ".zip", context.cacheDir)
    try {
      val slot = SaveStateStore.CLOUD_SLOT
      SlotArchive.write(store, slot, temp, local)
      val nonce = if (folder is YandexDriveFolder) local.sha.takeLast(32) else UUID.randomUUID().toString().replace("-", "")
      val name = "BF-${store.gameKey}-$slot-${local.time}-${local.sha}-$parent-$nonce"
      check(configuration(context) == settings) { "The cloud save folder changed" }
      val marker = cloudMarker + JSONObject().put("device", deviceName(context)).toString().toByteArray(Charsets.UTF_8)
      folder.publishSave(name, temp, store.gameKey, slot, title, local.time, marker)
    } finally {
      temp.delete()
    }
  }

  private fun download(context: Context, folder: CloudSaveFolder, store: SaveStateStore, remote: Remote,
    install: () -> Int?): Int? {
    val temp = File.createTempFile("cloud-save-", ".zip", context.cacheDir)
    try {
      folder.download(remote.name, temp)
      return SlotArchive.restore(context, store, temp, remote.header) { install() }
    } finally {
      temp.delete()
    }
  }

  private fun publishChoice(context: Context, folder: CloudSaveFolder, key: String, selected: String, parents: Set<String>,
    settings: String): String {
    val record = CloudSlotHistory.encode(key, selected, parents)
    val id = CloudSlotHistory.id(record)
    val archive = File.createTempFile("cloud-choice-", ".zip", context.cacheDir)
    try {
      ZipOutputStream(archive.outputStream()).use {
        it.putNextEntry(ZipEntry("choice.json").apply { time = 0 })
        it.write(record)
        it.closeEntry()
      }
      check(configuration(context) == settings) { "The cloud save folder changed" }
      val nonce = UUID.randomUUID().toString().replace("-", "")
      folder.publish("BF-choice-$key-$id-$nonce", archive, record)
      knownChoices.put("$key:$id", CloudSlotHistory.decode(key, id, record))
      return id
    } finally {
      archive.delete()
    }
  }

  fun choose(context: Context, catalog: Catalog, entry: GameVersions, action: Choice, item: CatalogItem?): DecisionResult {
    val settings = catalog.settings
    val slot = SaveStateStore.CLOUD_SLOT
    return withSyncLock(context) {
      if (configuration(context) != settings) return@withSyncLock DecisionResult(Decision.CHANGED)
      if (SettingsBackupStore(context).gameRunning() || LegacyMigration.pending(context))
        return@withSyncLock DecisionResult(Decision.BUSY)
      val key = entry.key
      val store = SaveStateStore(context, key)
      val destination = destination(context, settings)
      val folder = destination.folder
      val names = folder.names(key, slot)
      val copies = remoteArchives(names).filter { it.header.key.equals(key, ignoreCase = true) && it.header.slot == slot }
      val remote = item?.let { pick -> copies.firstOrNull { it.name == pick.archiveName && it.header.version.sha == pick.sha } }
      if (action != Choice.LOCAL && remote == null) return@withSyncLock DecisionResult(Decision.CHANGED)
      if (action == Choice.FREE_SLOT) {
        fun free() = CloudSlotHistory.freeManualSlot(store::occupied)
        if (store.locked { free() } == null) return@withSyncLock DecisionResult(Decision.NO_FREE_SLOT)
        val installed = download(context, folder, store, checkNotNull(remote)) {
          if (configuration(context) != settings || SettingsBackupStore(context).gameRunning()) null else free()
        }
        if (installed == null) return@withSyncLock DecisionResult(Decision.CHANGED)
        changes.update { it + 1 }
        return@withSyncLock DecisionResult(Decision.APPLIED, installed)
      }
      val history = graph(copies, remoteChoices(folder, names, key)[key.uppercase(Locale.ROOT)].orEmpty())
      val local = store.locked { localVersion(store) }
      if (history.incomplete || history.headIds() != entry.heads || local != entry.local?.version)
        return@withSyncLock DecisionResult(Decision.CHANGED)
      val selected = if (action == Choice.LOCAL) local?.sha else remote?.header?.version?.sha
      if (selected == null) return@withSyncLock DecisionResult(Decision.CHANGED)
      if (action == Choice.CLOUD && local?.sha != selected && store.metadata(slot).isProtected)
        return@withSyncLock DecisionResult(Decision.PROTECTED)

      val heads = history.headIds().toMutableSet()
      // Publish the unsynced local copy before changing slot 1, so it remains available as a version.
      if (local != null && !history.hasState(local.sha)) {
        upload(context, folder, store, local, "0", entry.title, settings)
        heads += local.sha
      }
      if (action == Choice.CLOUD && local?.sha != selected) {
        val installed = download(context, folder, store, checkNotNull(remote)) {
          slot.takeIf { configuration(context) == settings && !SettingsBackupStore(context).gameRunning() &&
            localVersion(store, force = true) == local && !store.metadata(slot).isProtected }
        }
        if (installed == null) return@withSyncLock DecisionResult(Decision.CHANGED)
        changes.update { it + 1 }
      } else if (store.locked { localVersion(store, force = true) } != local) {
        return@withSyncLock DecisionResult(Decision.CHANGED)
      }
      val only = heads.singleOrNull()
      val base = if (only != null && history.baseState(only) == selected) only
        else publishChoice(context, folder, key, selected, heads, settings)
      if (configuration(context) != settings) return@withSyncLock DecisionResult(Decision.CHANGED)
      val checkpoints = readCheckpoints(context)
      checkpoints.forDestination(destination).put(Target(key, slot).id, base)
      writeCheckpoints(context, checkpoints)
      changes.update { it + 1 }
      DecisionResult(Decision.APPLIED, slot)
    } ?: DecisionResult(Decision.BUSY)
  }

  private fun synchronize(context: Context, destination: Destination, settings: String,
    uploadOnly: Target?, uploadTitle: String? = null): Result {
    val folder = destination.folder
    val names = folder.names(uploadOnly?.key, SaveStateStore.CLOUD_SLOT)
    val choices = remoteChoices(folder, names, uploadOnly?.key)
    val remote = remoteArchives(names).filter { it.header.slot == SaveStateStore.CLOUD_SLOT }
      .groupBy { Target(it.header.key.uppercase(Locale.ROOT), it.header.slot) }
    val targets = uploadOnly?.let { setOf(it) } ?: (remote.keys + localTargets(context)).toSet()
    val allBases = readCheckpoints(context)
    val bases = allBases.forDestination(destination)
    var uploaded = 0
    var downloaded = 0
    var conflicts = 0
    var errors = 0
    val titles by lazy {
      if (folder is YandexDriveFolder || folder is GoogleDriveFolder) localGameTitles(context) else emptyMap()
    }
    for (target in targets) {
      if (configuration(context) != settings) break
      try {
        val store = SaveStateStore(context, target.key)
        val local = store.locked { localVersion(store) }
        val copies = remote[target].orEmpty()
        val history = graph(copies, choices[target.key.uppercase(Locale.ROOT)].orEmpty())
        val latest = history.latest
        when (CloudSlotHistory.next(history, local?.sha, bases.optString(target.id))) {
          CloudSlotHistory.Sync.IDLE -> Unit
          CloudSlotHistory.Sync.CONFLICT -> conflicts++
          CloudSlotHistory.Sync.ACKNOWLEDGE -> bases.put(target.id, checkNotNull(latest).id)
          CloudSlotHistory.Sync.UPLOAD -> {
            upload(context, folder, store, checkNotNull(local), latest?.id ?: "0", uploadTitle ?: titles[target.key], settings)
            uploaded++
            bases.put(target.id, local.sha)
          }
          CloudSlotHistory.Sync.DOWNLOAD -> {
            if (uploadOnly != null || CalibrationStore.activeGame(context) != null || LegacyMigration.pending(context)) continue
            if (store.metadata(target.slot).isProtected) {
              conflicts++
              continue
            }
            val node = checkNotNull(latest)
            val copy = copies.first { it.header.version.sha == node.state }
            val installed = download(context, folder, store, copy) {
              target.slot.takeIf { localVersion(store, force = true) == local && !store.metadata(it).isProtected &&
                configuration(context) == settings && !LegacyMigration.pending(context) }
            }
            if (installed != null) {
              bases.put(target.id, node.id)
              downloaded++
            } else conflicts++
          }
        }
      } catch (error: DriveSignInRequired) {
        throw error
      } catch (error: Exception) {
        errors++
        Log.w("hakuX-cloud-saves", "Slot sync failed for ${target.id}", error)
      }
    }
    if (downloaded > 0) changes.update { it + 1 }
    writeCheckpoints(context, allBases)
    return Result(uploaded, downloaded, conflicts, errors)
  }
}
