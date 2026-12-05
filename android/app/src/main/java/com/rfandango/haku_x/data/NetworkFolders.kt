package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import com.rfandango.haku_x.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal enum class NetworkFolderKind { SMB, HTTP, HOST }

internal data class NetworkFolder(val id: String, val kind: NetworkFolderKind, val address: URI) {
  val root: Uri get() = Uri.Builder().scheme(NetworkFolders.SCHEME).authority(id).build()
  fun game(path: List<String>): Uri = root.buildUpon().apply { path.forEach(::appendPath) }.build()
  val label: String get() = address.authority + address.path

  companion object {
    fun parse(input: String, kind: NetworkFolderKind): NetworkFolder? = runCatching {
      val text = input.trim()
      val uri = if (kind == NetworkFolderKind.SMB && text.startsWith("\\\\")) {
        val unc = text.drop(2)
        if ('/' in unc || '\\' !in unc) return null
        URI("smb", null, unc.substringBefore('\\'), -1, "/" + unc.substringAfter('\\').replace('\\', '/'), null, null)
      } else URI(text.replace(" ", "%20"))
      if (uri.host == null || uri.userInfo != null || uri.fragment != null || uri.query != null ||
        uri.port != -1 && uri.port !in 1..65535) return null
      // Check raw components too: an escaped slash cannot create a new directory boundary.
      val rawPath = uri.rawPath.trim('/')
      if (kind == NetworkFolderKind.HOST) {
        if (!uri.scheme.equals("https", true) || !uri.host.endsWith(".ts.net", true) ||
          rawPath !in setOf("", "boxforever")) return null
        val port = if (uri.port == 443) -1 else uri.port
        val address = URI("https", null, uri.host.lowercase(Locale.ROOT), port, "/boxforever", null, null)
        return NetworkFolder(NetworkFolders.digest(address.toASCIIString()).take(32), kind, address)
      }
      val path = rawPath.split('/').map { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }
      if (rawPath.isEmpty() || path.size > 64 || !path.all(NetworkFolders::validSegment)) return null
      when (kind) {
        NetworkFolderKind.SMB -> if (!uri.scheme.equals("smb", true)) return null
        NetworkFolderKind.HTTP -> if (!BuildConfig.HTTP_XISO_PROTOTYPE ||
          !(uri.scheme == "https" || HttpRangeImage.localUrl(uri)) || !NetworkFolders.imageName(path.last())) return null
        NetworkFolderKind.HOST -> error("Host address already parsed")
      }
      val port = if (kind == NetworkFolderKind.SMB && uri.port == 445 || kind == NetworkFolderKind.HTTP && uri.port == 80)
        -1 else uri.port
      val address = URI(uri.scheme.lowercase(Locale.ROOT), null, uri.host.lowercase(Locale.ROOT), port,
        path.joinToString("/", prefix = "/"), null, null)
      NetworkFolder(NetworkFolders.digest(address.toASCIIString()).take(32), kind, address)
    }.getOrNull()
  }
}

internal class NetworkLogin(val user: String, val password: CharArray) {
  override fun toString() = "NetworkLogin"
}

/** Network URIs carry a local ID and relative path. The login is encrypted by Android Keystore. */
internal class NetworkFolders(context: Context) {
  private val file = AtomicFile(File(context.noBackupFilesDir, "network-folders.json"))

  fun list(): List<NetworkFolder> {
    val all = read()
    return all.keys().asSequence().mapNotNull { folder(all.optJSONObject(it)) }.sortedBy { it.label }.toList()
  }

  fun find(uri: Uri): NetworkFolder? {
    if (!isNetwork(uri) || uri.query != null || uri.fragment != null || uri.userInfo != null ||
      uri.authority?.matches(ID) != true) return null
    val path = uri.pathSegments
    if (path.size > 64 || !path.all(::validSegment)) return null
    return folder(read().optJSONObject(uri.authority))
  }

  fun login(folder: NetworkFolder): NetworkLogin {
    val stored = read().optJSONObject(folder.id)?.optString("login").orEmpty()
    if (stored.isEmpty()) return NetworkLogin("", CharArray(0))
    val bytes = Base64.decode(stored, Base64.NO_WRAP)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
    cipher.updateAAD(folder.id.toByteArray())
    val clear = cipher.doFinal(bytes, 12, bytes.size - 12)
    return try {
      val json = JSONObject(clear.toString(Charsets.UTF_8))
      NetworkLogin(json.getString("user"), json.getString("password").toCharArray())
    } finally { clear.fill(0) }
  }

  fun save(folder: NetworkFolder, user: String, password: String) = synchronized(lock) {
    val all = read()
    val record = JSONObject().put("kind", folder.kind.name).put("address", folder.address.toASCIIString())
    if (user.isNotEmpty()) {
      val clear = JSONObject().put("user", user).put("password", password).toString().toByteArray()
      try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(folder.id.toByteArray())
        record.put("login", Base64.encodeToString(cipher.iv + cipher.doFinal(clear), Base64.NO_WRAP))
      } finally { clear.fill(0) }
    }
    all.put(folder.id, record)
    write(all)
  }

  fun remove(folder: NetworkFolder) = synchronized(lock) {
    val all = read()
    all.remove(folder.id)
    write(all)
  }

  private fun folder(json: JSONObject?): NetworkFolder? = json?.let {
    runCatching { NetworkFolder.parse(it.getString("address"), NetworkFolderKind.valueOf(it.getString("kind"))) }.getOrNull()
  }

  private fun read(): JSONObject = try {
    JSONObject(file.readFully().toString(Charsets.UTF_8))
  } catch (_: java.io.FileNotFoundException) {
    JSONObject()
  }

  private fun write(json: JSONObject) {
    val output = file.startWrite()
    try {
      output.write(json.toString().toByteArray())
      file.finishWrite(output)
    } catch (error: Exception) {
      file.failWrite(output)
      throw error
    }
  }

  private fun key(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(KEY, null) as? SecretKey)?.let { return it }
    if (!create) throw IOException("Network login unavailable")
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
      init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
      generateKey()
    }
  }

  companion object {
    const val SCHEME = "boxforever-net"
    private const val KEY = "boxforever-smb-login"
    private val ID = Regex("[0-9a-f]{32}")
    private val lock = Any()

    fun isNetwork(uri: Uri?) = uri?.scheme == SCHEME

    fun validSegment(value: String) = value.isNotBlank() && value.length <= 255 && value != "." && value != ".." &&
      value.none { it.isISOControl() || it in "/\\:<>|*?\"" }

    fun imageName(value: String) = value.endsWith(".iso", true) || value.endsWith(".xiso", true)

    fun digest(value: String) =
      MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
  }
}
