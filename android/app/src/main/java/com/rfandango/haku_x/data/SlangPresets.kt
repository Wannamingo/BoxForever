package com.rfandango.haku_x.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/** Installed packs are immutable. References are resolved inside the selected pack. */
internal class SlangPresets(private val root: File) {
  constructor(context: Context) : this(File(context.filesDir, "slang-presets"))

  data class Preset(val id: String, val label: String, val file: File)

  fun installed(): List<Preset> = root.listFiles().orEmpty().filter { packId.matches(it.name) }
    .flatMap(::presetsIn).sortedBy { it.label.lowercase(Locale.ROOT) }

  fun find(id: String?): Preset? {
    if (id == null || !validId(id)) return null
    val pack = File(root, id.substringBefore('/'))
    return presetsIn(pack).firstOrNull { it.id == id }
  }

  fun importZip(input: InputStream): List<Preset> = install { copy ->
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

  fun importFolder(context: Context, uri: Uri): List<Preset> = install { copy ->
    fun descend(folder: Uri, path: String) {
      for (child in GameDocuments.children(context, folder)) {
        require(safePath(child.name) && '/' !in child.name) { "Invalid document name" }
        val relative = if (path.isEmpty()) child.name else "$path/${child.name}"
        if (child.directory) {
          copy.directory(relative)
          descend(child.uri, relative)
        } else {
          val input = context.contentResolver.openInputStream(child.uri) ?: error("Cannot open $relative")
          input.use { copy.file(relative, it) }
        }
      }
    }
    descend(uri, "")
  }

  private fun install(unpack: (PackCopy) -> Unit): List<Preset> {
    check(root.isDirectory || root.mkdirs()) { "Cannot create the shader library" }
    val id = UUID.randomUUID().toString()
    val staging = File(root, ".$id")
    val target = File(root, id)
    check(staging.mkdir()) { "Cannot stage the shader package" }
    try {
      unpack(PackCopy(staging))
      val candidates = presetsIn(staging)
      require(candidates.isNotEmpty()) { "The package does not contain a .slangp preset" }
      val validator = SlangPackValidation(staging)
      val usable = mutableListOf<String>()
      var firstError: Exception? = null
      for (candidate in candidates) {
        try {
          validator.check(candidate.file)
          usable.add(candidate.label)
        } catch (e: Exception) {
          if (firstError == null) firstError = e
        }
      }
      if (usable.isEmpty()) throw checkNotNull(firstError)
      File(staging, MANIFEST).writeText(usable.joinToString("\n"), Charsets.UTF_8)
      check(staging.renameTo(target)) { "Cannot install the shader package" }
      return usable.map { Preset("$id/$it", it, File(target, it)) }
    } finally {
      staging.deleteRecursively()
    }
  }

  private fun presetsIn(pack: File): List<Preset> {
    if (!pack.isDirectory) return emptyList()
    val paths = if (packId.matches(pack.name)) {
      val manifest = File(pack, MANIFEST)
      if (!manifest.isFile) return emptyList()
      manifest.readLines()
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
    }

    private fun entry(relative: String): File {
      require(safePath(relative) && relative != MANIFEST) { "Invalid package path: $relative" }
      require(seen.size < 8192) { "Too many entries in the shader package" }
      require(seen.add(relative.lowercase(Locale.ROOT))) { "Duplicate package path: $relative" }
      return File(destination, relative)
    }
  }

  companion object {
    const val BUILTIN = "builtin"
    private const val MANIFEST = ".boxforever-presets"
    private const val MAX_PACK_BYTES = 192L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024
    private val packId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

    fun validId(id: String): Boolean = '/' in id && packId.matches(id.substringBefore('/')) &&
      safePath(id.substringAfter('/')) && id.endsWith(".slangp", true)

    internal fun safePath(path: String): Boolean = path.length in 1..512 &&
      path.split('/').let { parts -> parts.size <= 32 && parts.all { segment ->
        segment.isNotEmpty() && segment != "." && segment != ".." &&
          segment.none { it.code < 32 || it in ":\\%$" }
      } }
  }
}
