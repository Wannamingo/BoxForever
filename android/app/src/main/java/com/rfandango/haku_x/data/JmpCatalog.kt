package com.rfandango.haku_x.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Blocking I/O. Call from Dispatchers.IO only. No library data leaves the device. */
internal class JmpCatalog(private val file: File, private val seed: () -> String) {
  fun local(): JmpIndex = try {
    require(file.length() in 1..MAX_INDEX.toLong())
    JmpIndex.decode(file.readText())
  } catch (_: Exception) { JmpIndex.decode(seed()) }

  suspend fun refresh(force: Boolean): JmpIndex = lock.withLock {
    val context = currentCoroutineContext()
    val old = local()
    if (!force && old.fresh(System.currentTimeMillis())) return@withLock old
    val tree = read("https://api.github.com/repos/$REPO/git/trees/main?recursive=1".toHttpUrl(), MAX_INDEX)
    val next = JmpIndex.rebuild(tree.decodeToString(), old, System.currentTimeMillis()) { rev, changed, emit ->
      if (changed.size <= 8) {
        for (path in changed.keys) {
          context.ensureActive()
          emit(path, raw(rev, path))
        }
      } else {
        // Many revisions since the previous sync. Scan in memory without extracting any files.
        val zip = read("https://codeload.github.com/$REPO/zip/$rev".toHttpUrl(), 12 * MIB)
        archive(zip, changed.keys) { path, bytes ->
          context.ensureActive()
          emit(path, bytes)
        }
      }
    }
    context.ensureActive()
    store(next)
    next
  }

  internal fun store(index: JmpIndex) {
    val data = index.encode().toByteArray()
    require(data.size <= MAX_INDEX)
    val stage = File.createTempFile("jmp-index-", ".tmp", file.parentFile)
    try {
      stage.writeBytes(data)
      Files.move(stage.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally { stage.delete() }
  }

  fun download(index: JmpIndex, row: JmpIndex.Row): JmpPatch {
    require(row in index.rows && row.details != null)
    return row.verified(raw(index.rev, row.path))
  }

  companion object {
    const val ASSET = "jmp-index.json"
    private const val REPO = "JayYardley/Xbox-Magic-Patches-by-Jay"
    private const val MIB = 1024 * 1024
    private const val MAX_INDEX = 4 * MIB
    private val lock = Mutex()
    private val client by lazy {
      OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()
    }

    internal fun address(rev: String, path: String): HttpUrl {
      val builder = "https://raw.githubusercontent.com/$REPO/".toHttpUrl().newBuilder().addPathSegment(rev)
      path.split('/').forEach { builder.addPathSegment(it) }
      return builder.build()
    }

    private fun raw(rev: String, path: String) = read(address(rev, path), JmpPatch.MAX_PATCH)

    private fun read(url: HttpUrl, limit: Int): ByteArray {
      val request = Request.Builder().url(url).header("User-Agent", "BoxForever-JMP/4.0.0").build()
      return client.newCall(request).execute().use { response ->
        require(response.code == 200)
        val body = requireNotNull(response.body)
        require(body.contentLength() <= limit)
        bounded(body.byteStream(), limit)
      }
    }

    internal fun archive(bytes: ByteArray, paths: Set<String>, emit: (String, ByteArray) -> Unit) {
      ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        var remaining = 40 * MIB
        var entries = 0
        while (true) {
          val entry = zip.nextEntry ?: break
          require(++entries <= 10000)
          val path = entry.name.substringAfter('/', "")
          val selected = path in paths
          val data = bounded(zip, minOf(remaining, if (selected) JmpPatch.MAX_PATCH else 12 * MIB))
          remaining -= data.size
          if (selected) emit(path, data)
        }
      }
    }

    private fun bounded(input: InputStream, limit: Int): ByteArray {
      val bytes = ByteArrayOutputStream()
      val buf = ByteArray(16384)
      while (true) {
        val n = input.read(buf)
        if (n < 0) return bytes.toByteArray()
        require(bytes.size() <= limit - n)
        bytes.write(buf, 0, n)
      }
    }
  }
}
