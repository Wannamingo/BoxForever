package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import com.rfandango.haku_x.BundledDriverArchive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/** Preset dependencies stay inside their pack. Removing an entry keeps files shared with other presets. */
internal class SlangPresets(private val root: File) {
  constructor(context: Context) : this(File(context.filesDir, "slang-presets"))

  data class Preset(val id: String, val label: String, val file: File)
  data class ImportResult(val presets: List<Preset>, val skipped: Int, val parentOf: String? = null)
  private data class Entry(val preset: Preset, val fingerprint: String, val alreadyInstalled: Boolean = true)

  fun installed(preferred: String? = null): List<Preset> = locked {
    val unique = installedEntries().groupBy(Entry::fingerprint).values.map { group ->
      (group.firstOrNull { it.preset.id == preferred } ?: group.first()).preset
    }
    val counts = unique.groupingBy { it.label }.eachCount()
    unique.map {
      if (counts.getValue(it.label) == 1) it else it.copy(label = "${it.label} · ${it.id.take(8)}")
    }.sortedBy { it.label.lowercase(Locale.ROOT) }
  }

  fun find(id: String?): Preset? {
    if (id == null || !validId(id)) return null
    val pack = File(root, id.substringBefore('/'))
    return presetsIn(pack).firstOrNull { it.id == id }
  }

  fun select(store: ExperienceStore, game: String?, id: String?) = locked {
    check(!isImported(id) || find(id) != null) { "The shader preset is no longer installed" }
    store.setSlangPreset(game, id)
  }

  fun importZip(input: InputStream): ImportResult = install { copy ->
    ZipInputStream(input.buffered()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        val name = entry.name.replace('\\', '/')
        if (entry.isDirectory) {
          copy.directory(name.trimEnd('/'))
          require(zip.read() == -1) { "Unexpected data in a ZIP directory" }
        } else copy.file(name, zip)
      }
    }
  }

  fun importFolder(context: Context, uri: Uri, childName: String? = null): ImportResult {
    if (childName == null) {
      GameDocuments.grantedParent(context, uri)?.let { (parent, name) ->
        return importFolder(context, parent, name)
      }
    }
    val children = mutableMapOf<Uri, List<GameDocuments.Doc>>()
    fun list(folder: Uri) = children.getOrPut(folder) { GameDocuments.children(context, folder) }
    fun copyDocument(copy: PackCopy, file: Uri, path: String) {
      val input = context.contentResolver.openInputStream(file) ?: error("Cannot open $path")
      input.use { copy.file(path, it) }
    }
    val child = childName?.let { name ->
      require(safePath(name) && '/' !in name)
      list(uri).singleOrNull { it.directory && it.name == name }
        ?: throw MissingPresetFolder(name)
    }
    val originalName = childName ?: GameDocuments.stat(context, uri).name
    return install(
      parentOf = originalName,
      materialize = materialize@{ copy, path ->
        if (child != null) {
          // Resolve each segment from the granted tree, including sibling dependencies.
          var folder = uri
          val segments = path.split('/')
          for (name in segments.dropLast(1)) {
            folder = list(folder).singleOrNull { it.directory && it.name == name }?.uri ?: return@materialize
          }
          list(folder).singleOrNull { !it.directory && it.name == segments.last() }
            ?.let { copyDocument(copy, it.uri, path) }
        }
      },
    ) { copy ->
      fun descend(folder: Uri, path: String) {
        for (file in list(folder)) {
          require(safePath(file.name) && '/' !in file.name) { "Invalid document name" }
          val relative = if (path.isEmpty()) file.name else "$path/${file.name}"
          if (file.directory) {
            copy.directory(relative)
            descend(file.uri, relative)
          } else copyDocument(copy, file.uri, relative)
        }
      }
      descend(child?.uri ?: uri, childName.orEmpty())
    }
  }

  class MissingPresetFolder(val folderName: String) : IllegalArgumentException(folderName)

  /** Remove equivalent entries from every pack so an older copy cannot reappear in the picker. */
  fun deletePreset(id: String): Set<String> = locked {
    val entries = installedEntries()
    val identity = entries.firstOrNull { it.preset.id == id }?.fingerprint ?: return@locked emptySet()
    val removed = entries.filter { it.fingerprint == identity }.map { it.preset.id }.toSet()
    for (packId in removed.map { it.substringBefore('/') }.distinct()) {
      val pack = File(root, packId)
      val kept = presetsIn(pack).filterNot { it.id in removed }
      if (kept.isEmpty()) {
        val retired = File(root, ".${UUID.randomUUID()}.removed")
        Files.move(pack.toPath(), retired.toPath(), StandardCopyOption.ATOMIC_MOVE)
        retired.deleteRecursively()
      } else {
        val validator = SlangPackValidation(pack)
        val unused = runCatching {
          val stillUsed = kept.flatMapTo(HashSet()) { validator.check(it.file) }
          entries.filter { it.preset.id in removed && it.preset.id.substringBefore('/') == packId }
            .flatMap { validator.check(it.preset.file) }.toSet() - stillUsed
        }.getOrDefault(emptySet())
        writeMetadata(File(pack, MANIFEST), kept.joinToString("\n") { it.id.substringAfter('/') })
        unused.forEach { it.delete() }
      }
    }
    removed
  }

  /** Clear all owned import files, including unlisted packs and interrupted staging. */
  fun deleteAll(clearSelections: () -> Unit) = withFileLock(IMPORT_LOCK_FILE, IMPORT_PROCESS_LOCK) {
    locked {
      clearSelections()
      val deleteTree = object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          Files.delete(file)
          return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
          if (exc != null) throw exc
          Files.delete(dir)
          return FileVisitResult.CONTINUE
        }
      }
      Files.newDirectoryStream(root.toPath()).use { entries ->
        for (entry in entries) {
          val name = entry.fileName.toString()
          if (name != LIBRARY_LOCK_FILE && name != IMPORT_LOCK_FILE) Files.walkFileTree(entry, deleteTree)
        }
      }
    }
  }

  private fun install(
    parentOf: String? = null,
    materialize: ((PackCopy, String) -> Unit)? = null,
    unpack: (PackCopy) -> Unit,
  ): ImportResult = withFileLock(IMPORT_LOCK_FILE, IMPORT_PROCESS_LOCK) {
    val id = UUID.randomUUID().toString()
    val staging = File(root, ".$id")
    val target = File(root, id)
    check(staging.mkdir()) { "Cannot stage the shader package" }
    try {
      val copy = PackCopy(staging)
      unpack(copy)
      val candidates = presetsIn(staging)
      require(candidates.isNotEmpty()) { "The package does not contain a .slangp preset" }
      val validator = SlangPackValidation(staging) { materialize?.invoke(copy, it) }
      val hashes = Fingerprints()
      val usable = mutableListOf<Entry>()
      var firstError: Exception? = null
      var outside = false
      for (candidate in candidates) {
        try {
          val fingerprint = hashes.of(candidate.file, validator.check(candidate.file))
          usable.add(Entry(Preset("$id/${candidate.label}", candidate.label, File(target, candidate.label)),
            fingerprint, alreadyInstalled = false))
        } catch (e: Exception) {
          if (e is SlangPackValidation.OutsidePackage) outside = true
          if (firstError == null) firstError = e
        }
      }
      val missingParent = parentOf?.takeIf { outside && it.isNotBlank() }
      if (usable.isEmpty() && missingParent == null) throw checkNotNull(firstError)
      locked {
        val existing = installedEntries().distinctBy(Entry::fingerprint).associateBy(Entry::fingerprint)
        val selected = usable.distinctBy(Entry::fingerprint).map { existing[it.fingerprint] ?: it }
        val additions = selected.filterNot(Entry::alreadyInstalled)
        if (additions.isNotEmpty()) {
          File(staging, MANIFEST).writeText(additions.joinToString("\n") { it.preset.label })
          writeFingerprints(staging, additions)
          Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        ImportResult(selected.map(Entry::preset), candidates.size - usable.size, missingParent)
      }
    } finally {
      staging.deleteRecursively()
    }
  }

  private fun installedEntries(): List<Entry> = root.listFiles().orEmpty().filter { packId.matches(it.name) }
    .sortedBy { it.name }.flatMap { pack ->
      val presets = presetsIn(pack)
      if (presets.isEmpty()) return@flatMap emptyList()
      val cache = File(pack, FINGERPRINTS)
      val known = runCatching { cache.readLines() }.getOrDefault(emptyList()).mapNotNull { line ->
        val hash = line.substringBefore('\t')
        if (digestId.matches(hash) && '\t' in line) line.substringAfter('\t') to hash else null
      }.toMap()
      val validator = SlangPackValidation(pack)
      val hashes = Fingerprints()
      val entries = presets.map { preset ->
        val hash = known[preset.label] ?: runCatching { hashes.of(preset.file, validator.check(preset.file)) }.getOrNull()
        Entry(preset, hash ?: preset.id)
      }
      if (entries.any { digestId.matches(it.fingerprint) && known[it.preset.label] != it.fingerprint }) {
        runCatching { writeFingerprints(pack, entries) }
      }
      entries
    }

  private fun writeFingerprints(pack: File, entries: List<Entry>) = writeMetadata(File(pack, FINGERPRINTS),
    entries.filter { digestId.matches(it.fingerprint) }.joinToString("\n") { "${it.fingerprint}\t${it.preset.label}" })

  private fun writeMetadata(destination: File, text: String) {
    val staging = File.createTempFile(".boxforever-", ".tmp", destination.parentFile)
    try {
      staging.writeText(text)
      Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally { staging.delete() }
  }

  private fun ensureLibrary() {
    check(root.isDirectory || root.mkdirs() || root.isDirectory) { "Cannot create the shader library" }
    check(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Invalid shader library directory" }
  }

  private fun <T> locked(action: () -> T): T = withFileLock(LIBRARY_LOCK_FILE, PROCESS_LOCK, action)

  private fun <T> withFileLock(name: String, monitor: Any, action: () -> T): T = synchronized(monitor) {
    ensureLibrary()
    RandomAccessFile(File(root, name), "rw").use { handle ->
      handle.channel.lock().use { action() }
    }
  }

  private class Fingerprints {
    private val files = mutableMapOf<File, String>()

    fun of(preset: File, dependencies: Set<File>): String {
      val parent = checkNotNull(preset.canonicalFile.parentFile).toPath()
      val entries = dependencies.associateBy { parent.relativize(it.toPath()).toString().replace('\\', '/') }
      val digest = MessageDigest.getInstance("SHA-256")
      for ((path, file) in entries.toSortedMap()) {
        digest.update(path.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(files.getOrPut(file) { BundledDriverArchive.sha256(file) }.toByteArray())
      }
      return digest.digest().joinToString("") { "%02x".format(it) }
    }
  }

  private fun presetsIn(pack: File): List<Preset> {
    if (!pack.isDirectory) return emptyList()
    val paths = if (packId.matches(pack.name)) {
      val manifest = File(pack, MANIFEST)
      if (!manifest.isFile) return emptyList()
      runCatching { manifest.readLines() }.getOrDefault(emptyList())
    } else pack.walkTopDown().filter { it.isFile && it.extension.equals("slangp", true) }
      .map { it.relativeTo(pack).invariantSeparatorsPath }.toList()
    return paths.filter(::safePath).map { Preset("${pack.name}/$it", it, File(pack, it)) }.filter { it.file.isFile }
  }

  private class PackCopy(private val destination: File) {
    private val seen = HashSet<String>()
    private var bytes = 0L
    private val buffer = ByteArray(32 * 1024)

    fun directory(relative: String) {
      val target = entry(relative)
      check(target.isDirectory || target.mkdirs()) { "Cannot create $relative" }
    }

    fun file(relative: String, input: InputStream) {
      val target = entry(relative)
      check(!target.exists()) { "Conflicting package path: $relative" }
      val parent = checkNotNull(target.parentFile)
      check(parent.isDirectory || parent.mkdirs()) { "Cannot create the folder for $relative" }
      var complete = false
      try {
        target.outputStream().use { output ->
          var size = 0L
          while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            bytes += n
            size += n
            require(bytes <= MAX_PACK_BYTES && size <= MAX_ENTRY_BYTES) { "Shader package exceeds its size limit" }
            output.write(buffer, 0, n)
          }
        }
        complete = true
      } finally {
        if (!complete) target.delete()
      }
    }

    private fun entry(relative: String): File {
      require(safePath(relative) && relative != MANIFEST && relative != FINGERPRINTS) { "Invalid package path: $relative" }
      require(seen.size < 8192) { "Too many entries in the shader package" }
      require(seen.add(relative.lowercase(Locale.ROOT))) { "Duplicate package path: $relative" }
      return File(destination, relative)
    }
  }

  companion object {
    const val BUILTIN = "builtin"
    private const val MANIFEST = ".boxforever-presets"
    private const val FINGERPRINTS = ".boxforever-fingerprints"
    private const val LIBRARY_LOCK_FILE = ".lock"
    private const val IMPORT_LOCK_FILE = ".import.lock"
    private const val MAX_PACK_BYTES = 192L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
    private val packId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val digestId = Regex("[0-9a-f]{64}")
    private val PROCESS_LOCK = Any()
    private val IMPORT_PROCESS_LOCK = Any()

    fun validId(id: String): Boolean = '/' in id && packId.matches(id.substringBefore('/')) &&
      safePath(id.substringAfter('/')) && id.endsWith(".slangp", true)

    fun isImported(id: String?): Boolean = id != null && validId(id)

    internal fun safePath(path: String): Boolean = path.length in 1..512 &&
      path.split('/').let { parts -> parts.size <= 32 && parts.all { segment ->
        segment.isNotEmpty() && segment != "." && segment != ".." &&
          segment.none { it.code < 32 || it in ":\\%$" }
      } }
  }
}
