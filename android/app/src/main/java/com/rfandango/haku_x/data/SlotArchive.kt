package com.rfandango.haku_x.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.DataInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** One portable emulator slot and exactly the cache blobs referenced by its state. */
internal object SlotArchive {
  val gameKey = Regex("[0-9A-Fa-f]{8}\\.[0-9]+")
  private const val MAX_BYTES = 8L * 1024 * 1024 * 1024
  private const val META = "slot.json"
  private const val STATE = "state.hxs"
  private const val FRAME = "frame.jpg"
  private val blobName = Regex("[0-9a-f]{32}(\\.gz)?")

  data class Version(val sha: String, val time: Long)
  data class Header(val key: String, val slot: Int, val version: Version)

  fun copyArchive(context: Context, uri: Uri, target: File) {
    checkNotNull(context.contentResolver.openInputStream(uri)).use { copyArchive(it, target) }
  }

  fun copyArchive(input: InputStream, target: File) {
    target.outputStream().use { output ->
      val buffer = ByteArray(128 * 1024)
      var bytes = 0L
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        bytes += n
        require(bytes <= MAX_BYTES + 16 * 1024 * 1024)
        output.write(buffer, 0, n)
      }
    }
  }

  fun digest(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
      val buffer = ByteArray(128 * 1024)
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        md.update(buffer, 0, n)
      }
    }
    return hex(md.digest())
  }

  private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }

  // Use NIO in both the cloud scan and the locked archive writer. Android's
  // java.io timestamp may discard fractional seconds.
  internal fun version(file: File, modified: FileTime = Files.getLastModifiedTime(file.toPath())) =
    Version(digest(file), modified.toMillis())

  internal fun preview(archive: File): ByteArray? = ZipFile(archive).use { zip ->
    val frame = zip.getEntry(FRAME)?.takeIf { !it.isDirectory && it.size in 1..MAX_PREVIEW_BYTES } ?: return@use null
    zip.getInputStream(frame).use { input ->
      ByteArray(frame.size.toInt()).also {
        DataInputStream(input).readFully(it)
        require(input.read() == -1)
      }
    }
  }

  internal const val MAX_PREVIEW_BYTES = 2L * 1024 * 1024

  fun write(store: SaveStateStore, slot: Int, target: File, expected: Version? = null): Header = store.locked {
    writeLocked(store,slot,target,expected)
  }

  /** Caller holds the slot lock across both the archive and the following mutation. */
  internal fun writeLocked(store: SaveStateStore,slot:Int,target:File,expected:Version?=null):Header {
    require(gameKey.matches(store.gameKey) && slot in 0..SaveStateStore.QUICK_SLOT)
    val state = store.state(slot)
    check(state.isFile)
    val version = version(state)
    check(expected == null || expected == version) { "The slot changed during sync" }
    val cache = File(store.dir, "blobs")
    val files = linkedMapOf(STATE to state)
    store.thumb(slot).takeIf { it.isFile }?.let { files[FRAME] = it }
    val references = references(state, store.gameKey)
    for (hash in references) {
      val blob = listOf(File(cache, "$hash.gz"), File(cache, hash)).firstOrNull { it.isFile }
        ?: error("A cache file required by this slot is missing")
      files["blobs/${blob.name}"] = blob
    }
    val size=files.values.sumOf { it.length() }
    require(size <= MAX_BYTES)
    if(target.parentFile!!.usableSpace < StorageBudget.required(size))
      throw java.io.IOException("Storage: ${StorageBudget.required(size)/StorageBudget.MB} MB")
    ZipOutputStream(target.outputStream().buffered()).use { zip ->
      zip.setLevel(0) // HXS and most blobs are already compressed.
      zip.putNextEntry(ZipEntry(META).apply { time = version.time })
      zip.write(JSONObject().put("format", 1).put("game", store.gameKey).put("slot", slot)
        .put("sha256", version.sha).put("savedAt", version.time).toString().toByteArray())
      zip.closeEntry()
      for ((name, file) in files) {
        check(!Files.isSymbolicLink(file.toPath()))
        zip.putNextEntry(ZipEntry(name).apply { time = version.time })
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
      }
    }
    return Header(store.gameKey, slot, version)
  }

  fun restore(context: Context, store: SaveStateStore, archive: File, expected: Header? = null,
    install: (Header) -> Int?): Int? {
    val stage = Files.createTempDirectory(context.cacheDir.toPath(), "slot-import-").toFile()
    try {
      ZipFile(archive).use { zip ->
        val all = zip.entries().toList()
        val byName = all.associateBy { it.name }
        require(all.size == byName.size && all.size <= 16386 && all.all { !it.isDirectory && it.size in 0..MAX_BYTES } &&
          all.sumOf { it.size } <= MAX_BYTES) { "Invalid slot archive" }
        val meta = byName.getValue(META)
        require(meta.size in 1..4096)
        val text = ByteArray(meta.size.toInt())
        DataInputStream(zip.getInputStream(meta)).use {
          it.readFully(text)
          require(it.read() == -1)
        }
        val data = JSONObject(String(text, Charsets.UTF_8))
        val header = Header(data.getString("game"), data.getInt("slot"),
          Version(data.getString("sha256"), data.getLong("savedAt")))
        require(data.getInt("format") == 1 && header.key.equals(store.gameKey, true) &&
          gameKey.matches(header.key) && header.slot in 0..SaveStateStore.QUICK_SLOT &&
          header.version.sha.matches(Regex("[0-9a-f]{64}")) && header.version.time > 0 &&
          (expected == null || expected == header)) { "The archive belongs to a different game edition or slot" }

        fun extract(entry: ZipEntry, target: File) {
          val crc = CRC32()
          CheckedInputStream(zip.getInputStream(entry), crc).use { input ->
            target.outputStream().use { output ->
              val buffer = ByteArray(128 * 1024)
              var total = 0L
              while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= entry.size)
                output.write(buffer, 0, n)
              }
              require(total == entry.size && crc.value == entry.crc) { "Damaged slot archive" }
            }
          }
        }
        val state = File(stage, STATE)
        extract(byName.getValue(STATE), state)
        require(digest(state) == header.version.sha)
        Files.setLastModifiedTime(state.toPath(), FileTime.fromMillis(header.version.time))
        val refs = references(state, header.key)
        val blobs = byName.keys.filter { it.startsWith("blobs/") }
        require(byName.keys.all { it in setOf(META, STATE, FRAME) || it in blobs } &&
          blobs.all { blobName.matches(it.removePrefix("blobs/")) } &&
          blobs.size == refs.size && blobs.map { it.substringAfter('/').removeSuffix(".gz") }.toSet() == refs) {
          "The archive is missing cache files or has unexpected entries"
        }
        for (name in blobs) extract(byName.getValue(name), File(stage, name.substringAfter('/')))
        val frame = byName[FRAME]?.let { extract(it, File(stage, FRAME)); File(stage, FRAME) }
        return store.locked {
          if (CalibrationStore.activeGame(context) != null) return@locked null
          val slot = install(header) ?: return@locked null
          require(slot in 0..SaveStateStore.QUICK_SLOT && !store.metadata(slot).isProtected)
          store.prepare()
          val dest = File(store.dir, "blobs")
          if (blobs.isNotEmpty()) check(dest.isDirectory || dest.mkdirs())
          for (name in blobs) {
            val filename = name.substringAfter('/')
            val file = File(stage, filename)
            val target = File(dest, filename)
            if (target.exists()) {
              check(target.isFile && target.length() == file.length() && digest(file) == digest(target)) {
                "A cache file conflicts with the archive"
              }
            } else Files.move(file.toPath(), target.toPath(), ATOMIC_MOVE)
          }
          // Commit the state after every referenced blob is in place.
          Files.move(state.toPath(), store.state(slot).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
          runCatching {
            if (frame == null) store.thumb(slot).delete()
            else Files.move(frame.toPath(), store.thumb(slot).toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
          }
          slot
        }
      }
    } finally {
      stage.deleteRecursively()
    }
  }

  fun shareFile(context: Context, store: SaveStateStore, slot: Int): File {
    val root = File(context.cacheDir, "shared-states").apply { mkdirs() }
    root.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 24 * 60 * 60 * 1000L }
      ?.forEach { it.deleteRecursively() }
    val folder = Files.createTempDirectory(root.toPath(), "send-").toFile()
    val target = File(folder, "BoxForever-${store.gameKey}-slot$slot.zip")
    try {
      write(store, slot, target)
      return target
    } catch (error: Exception) {
      folder.deleteRecursively()
      throw error
    }
  }

  fun shareIntent(context: Context, file: File, chooserTitle: String): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.game-media", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    return Intent.createChooser(send, chooserTitle)
  }

  // The native container writes a section table followed by CACHE v1/v2 (native/state/cache.def).
  internal fun references(file: File, key: String?): Set<String> = RandomAccessFile(file, "r").use { input ->
    fun u32() = Integer.reverseBytes(input.readInt())
    fun u64() = java.lang.Long.reverseBytes(input.readLong())
    require(u32() == 0x31535848 && u32() == 1)
    val header = u32()
    val titleId = u32().toUInt()
    require(header in 4..4096 && (key == null || titleId == key.substringBefore('.').toUInt(16)))
    input.seek(12L + header)
    val count = u32()
    require(count in 1..128)
    var cache: ByteArray? = null
    repeat(count) {
      val tag = u32()
      val version = u32()
      val offset = u64()
      val length = u64()
      val crc = u32().toUInt().toLong()
      u32()
      require(offset >= 0 && length >= 0 && offset <= input.length() && length <= input.length() - offset)
      if (tag == 0x48434143) {
        require(cache == null && version in 1..2 && length in 4..(12L * 1024 * 1024))
        val next = input.filePointer
        input.seek(offset)
        cache = ByteArray(length.toInt()).also { input.readFully(it) }
        require(CRC32().apply { update(cache!!) }.value == crc)
        input.seek(next)
      }
    }
    val reader = ByteBuffer.wrap(cache ?: return@use emptySet()).order(ByteOrder.LITTLE_ENDIAN)
    val parts = reader.int
    require(parts in 1..6)
    val hashes = LinkedHashSet<String>()
    repeat(parts) {
      reader.int
      val raw = reader.int
      val dirs = reader.int
      val files = reader.int
      require(raw in 0..524288 && dirs in 0..16384 && files in 0..16384 &&
        raw + dirs * 256 + files * 288 <= reader.remaining())
      reader.position(reader.position() + raw + dirs * 256)
      repeat(files) {
        reader.position(reader.position() + 272)
        hashes.add(hex(ByteArray(16).also { reader.get(it) }))
      }
    }
    require(!reader.hasRemaining())
    hashes
  }
}
