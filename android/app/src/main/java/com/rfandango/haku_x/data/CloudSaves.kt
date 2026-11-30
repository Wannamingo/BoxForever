package com.rfandango.haku_x.data

import android.accounts.Account

import android.content.Context
import android.content.Intent
import android.net.Uri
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

/** Synchronizes immutable ZIPs in the selected cloud or Android folder. */
internal object CloudSaves {
  private val format = Regex("BF-([0-9A-Fa-f]{8}\\.[0-9]+)-(\\d{1,2})-(\\d{1,16})-([0-9a-f]{64})-(0|[0-9a-f]{64})-([0-9a-f]{32})\\.zip")
  private val executor = Executors.newSingleThreadExecutor()
  private val changes = MutableStateFlow(0)
  private data class CachedVersion(val identity: Any, val size: Long, val version: SlotArchive.Version)
  private val versions = HashMap<String, CachedVersion>()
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
    val archiveName: String, val previewName: String?, val ready: Boolean)

  class Catalog internal constructor(val entries: List<CatalogItem>, private val folder: CloudSaveFolder,
    private val settings: String) {
    fun preview(context: Context, item: CatalogItem): ByteArray? =
      item.previewName?.takeIf { configuration(context) == settings }?.let(folder::preview)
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

  fun catalog(context: Context): Catalog {
    val settings = configuration(context)?.takeIf { it.startsWith('{') } ?: throw DriveSignInRequired()
    val drive = JSONObject(settings)
    if (!drive.has("provider")) throw DriveSignInRequired()
    val folder = driveFolder(context, CloudDrive.valueOf(drive.getString("provider")), drive)
    val titles = localGameTitles(context)
    val entries = remoteArchives(folder.names(), includeUnfinished = true)
      .sortedWith(compareByDescending<Remote> { it.header.version.time }
        .thenByDescending { it.ready }.thenByDescending { it.preview != null })
      .distinctBy { Triple(it.header.key, it.header.slot, it.header.version.sha) }
      .map { item ->
        val header = item.header
        val title = item.title?.takeUnless { it == "Xbox" } ?: titles[header.key] ?: header.key
        CatalogItem(header.key, title, header.slot, header.version.time, item.name, item.preview, item.ready)
      }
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
    val file = File(context.filesDir, ".cloud-save-sync.lock")
    RandomAccessFile(file, "rw").use { lock ->
      val handle = try { lock.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
      if (handle == null) return Result(inProgress = true)
      handle.use {
        if (configuration(context) != settings) return Result()
        if (!settings.startsWith('{')) {
          return synchronize(context, AndroidSaveFolder(context.contentResolver, Uri.parse(settings)), settings,
            settings, uploadOnly)
        }
        val dav = JSONObject(settings)
        if (dav.has("provider")) {
          val provider = CloudDrive.valueOf(dav.getString("provider"))
          val directory = dav.getString("folderId")
          val account = dav.getString("accountId")
          val folder = driveFolder(context, provider, dav)
          val checkpointDir = if (provider == CloudDrive.YANDEX) directory.removePrefix("app:/") else directory
          return synchronize(context, folder, "${provider.name}|$account|$checkpointDir", settings, uploadOnly, uploadTitle)
        }
        val address = dav.getString("address")
        val username = dav.getString("username")
        val password = decrypt(dav, "password", "boxforever-webdav-credentials")
        return synchronize(context, WebDavSaveFolder(WebDavSaveFolder.endpoint(address), username, password),
          "webdav|$address|$username", settings, uploadOnly)
      }
    }
  }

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

  private fun synchronize(context: Context, folder: CloudSaveFolder, checkpointKey: String, settings: String,
    uploadOnly: Target?, uploadTitle: String? = null): Result {
    val remote = remoteArchives(folder.names(uploadOnly?.key, SaveStateStore.CLOUD_SLOT))
      .filter { it.header.slot == SaveStateStore.CLOUD_SLOT }
      .groupBy { Target(it.header.key, it.header.slot) }
    val localTargets = SaveStateStore.root(context).listFiles().orEmpty().filter {
      it.isDirectory && SlotArchive.gameKey.matches(it.name) &&
        SaveStateStore(context, it.name).state(SaveStateStore.CLOUD_SLOT).isFile
    }.map { Target(it.name, SaveStateStore.CLOUD_SLOT) }
    val targets = uploadOnly?.let { setOf(it) } ?: (remote.keys + localTargets).toSet()
    val checkpoint = AtomicFile(File(context.filesDir, "cloud-saves-versions.json"))
    val allBases = runCatching { JSONObject(String(checkpoint.readFully(), Charsets.UTF_8)) }.getOrElse { JSONObject() }
    val bases = allBases.optJSONObject(checkpointKey) ?: JSONObject().also { allBases.put(checkpointKey, it) }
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
        val state = store.state(target.slot)
        fun version(force: Boolean = false): SlotArchive.Version? {
          if (!state.isFile) {
            versions.remove(target.id)
            return null
          }
          val attrs = Files.readAttributes(state.toPath(), BasicFileAttributes::class.java)
          val modified = attrs.lastModifiedTime()
          val timestamp = modified.toMillis()
          val identity = attrs.fileKey()
          val cached = versions[target.id]
          if (!force && identity != null && cached != null && cached.identity == identity && cached.size == attrs.size() &&
            cached.version.time == timestamp) return cached.version
          val fresh = SlotArchive.version(state, modified)
          if (identity != null) versions[target.id] = CachedVersion(identity, attrs.size(), fresh)
          return fresh
        }
        val local = store.locked { version() }
        val copies = remote[target].orEmpty()
        val base = bases.optString(target.id, "")
        // Historical copies remain in the folder. A known common version distinguishes
        // an update from two independently edited saves in the same slot.
        val superseded = copies.mapTo(HashSet()) { it.parent }
        val heads = copies.filter { it.header.version.sha !in superseded }.distinctBy { it.header.version.sha }
        if (copies.isNotEmpty() && heads.size != 1) {
          conflicts++
          continue
        }
        val latest = heads.singleOrNull()
        val later = latest?.header?.version
        when {
          local == null && base.isNotEmpty() -> Unit // local deletion stays local
          local?.sha == later?.sha -> local?.let { bases.put(target.id, it.sha) }
          // Importing an old copy back into the same slot must not create a
          // cycle in the content-hash history shared by other devices.
          local != null && copies.any { it.header.version.sha == local.sha } -> conflicts++
          local != null && (latest == null || later?.sha == base) -> {
            val temp = File.createTempFile("cloud-save-", ".zip", context.cacheDir)
            try {
              SlotArchive.write(store, target.slot, temp, local)
              val parent = later?.sha ?: "0"
              val nonce = if (folder is YandexDriveFolder) local.sha.takeLast(32)
                else UUID.randomUUID().toString().replace("-", "")
              val name = "BF-${target.key}-${target.slot}-${local.time}-${local.sha}-$parent-$nonce"
              if (configuration(context) != settings) break
              folder.publishSave(name, temp, target.key, target.slot, uploadTitle ?: titles[target.key], local.time)
              uploaded++
              bases.put(target.id, local.sha)
            } finally {
              temp.delete()
            }
          }
          latest != null && (local == null || local.sha == base) -> {
            if (uploadOnly != null || CalibrationStore.activeGame(context) != null) continue
            if (store.metadata(target.slot).isProtected) {
              conflicts++
              continue
            }
            val temp = File.createTempFile("cloud-save-", ".zip", context.cacheDir)
            try {
              folder.download(latest.name, temp)
              val installed = SlotArchive.restore(context, store, temp, latest.header) {
                target.slot.takeIf { version(force = true) == local && !store.metadata(it).isProtected &&
                  configuration(context) == settings }
              }
              if (installed != null) {
                bases.put(target.id, latest.header.version.sha)
                downloaded++
              } else conflicts++
            } finally {
              temp.delete()
            }
          }
          else -> conflicts++
        }
      } catch (error: DriveSignInRequired) {
        throw error
      } catch (error: Exception) {
        errors++
        Log.w("hakuX-cloud-saves", "Slot sync failed for ${target.id}", error)
      }
    }
    if (downloaded > 0) changes.update { it + 1 }
    val out = checkpoint.startWrite()
    try {
      out.write(allBases.toString().toByteArray(Charsets.UTF_8))
      checkpoint.finishWrite(out)
    } catch (error: Exception) {
      checkpoint.failWrite(out)
      throw error
    }
    return Result(uploaded, downloaded, conflicts, errors)
  }
}
