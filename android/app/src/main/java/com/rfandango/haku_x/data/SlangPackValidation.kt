package com.rfandango.haku_x.data

import java.io.File

/** Checks the parts of a Slang package that can name files before handing it to the native runtime. */
internal class SlangPackValidation(root: File, private val materialize: (String) -> Unit = {}) {
  private val root = root.canonicalFile
  class OutsidePackage(name: String) : IllegalArgumentException("Shader reference leaves the package: $name")

  fun check(file: File): Set<File> {
    val manifests = linkedMapOf<File, List<Pair<String, String>>>()
    val visitedShaders = HashSet<File>()
    val textures = HashSet<File>()
    readManifest(file.canonicalFile, manifests, emptySet())
    val values = manifests.values.flatten()
    val textureNames = values.filter { it.first == "textures" }
      .flatMap { it.second.split(';').map(String::trim).filter(String::isNotEmpty) }.toSet()
    require(values.filter { it.first == "shaders" }.let { passes ->
      passes.isNotEmpty() && passes.all { (it.second.toIntOrNull() ?: 0) in 1..16 }
    }) { "Expected 1–16 shader passes in ${file.name}" }
    require(textureNames.size <= 32 && textureNames.all { key.matches(it) }) { "Invalid texture declarations" }
    for ((manifest, settings) in manifests) {
      for ((name, value) in settings) {
        when {
          shader.matches(name) -> {
            val source = resolve(manifest, value, setOf("slang"))
            checkShader(source, visitedShaders, emptySet())
          }
          name in textureNames -> textures.add(resolve(manifest, value, imageExtensions))
        }
      }
    }
    require(visitedShaders.isNotEmpty()) { "No shader source in ${file.name}" }
    return manifests.keys + visitedShaders + textures
  }

  private fun readManifest(file: File, manifests: MutableMap<File, List<Pair<String, String>>>, stack: Set<File>) {
    require(file !in stack && stack.size < 16) { "Too many nested or cyclic preset references" }
    if (file in manifests) return
    require(manifests.size < 32) { "Too many referenced presets" }
    val values = mutableListOf<Pair<String, String>>()
    manifests[file] = values
    for (line in text(file).lineSequence().map(String::trim)) {
      val ref = reference.matchEntire(line)
      when {
        ref != null -> readManifest(resolve(file, ref.groupValues[1], setOf("slangp")), manifests, stack + file)
        line.startsWith("#reference") -> error("Invalid preset reference in ${file.name}")
        line.isEmpty() || line.startsWith('#') -> Unit
        else -> {
          val assignment = setting.matchEntire(line) ?: error("Invalid preset setting in ${file.name}")
          values.add(assignment.groupValues[1] to assignment.groupValues[2].ifEmpty { assignment.groupValues[3].trim() })
        }
      }
    }
  }

  private fun checkShader(file: File, seen: MutableSet<File>, stack: Set<File>) {
    require(file !in stack && stack.size < 32) { "Too many nested or cyclic shader includes" }
    if (!seen.add(file)) return
    require(seen.size <= 128) { "Too many shader source files" }
    for (line in text(file).lineSequence().map(String::trim)) {
      val directive = include.matchEntire(line)
      if (directive == null) {
        require(!line.startsWith("#include") && !line.startsWith("#pragma include_optional")) {
          "Unsupported include in ${file.name}"
        }
        continue
      }
      val optional = directive.groupValues[1] == "pragma include_optional"
      val source = resolve(file, directive.groupValues[2], shaderExtensions, optional)
      if (source.isFile) checkShader(source, seen, stack + file)
    }
  }

  private fun resolve(from: File, name: String, extensions: Set<String>, optional: Boolean = false): File {
    require(name.length in 1..512 && !name.startsWith('/') && name.none { it.code < 32 || it in ":\\%$\"#" }) {
      "Unsupported package reference in ${from.name}"
    }
    val file = File(from.parentFile, name).canonicalFile
    if (!file.toPath().startsWith(root.toPath())) throw OutsidePackage(name)
    require(file.extension.lowercase() in extensions) { "Missing or unsupported shader dependency: $name" }
    if (!file.isFile) {
      val relative = file.relativeTo(root).invariantSeparatorsPath
      require(SlangPresets.safePath(relative)) { "Invalid dependency path: $name" }
      materialize(relative)
    }
    require(optional || file.isFile) {
      "Missing or unsupported shader dependency: $name"
    }
    return file
  }

  private fun text(file: File): String {
    require(file.isFile && file.length() in 1..1_048_576) { "Shader source is missing or too large: ${file.name}" }
    val text = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
    require('\u0000' !in text && '\uFFFD' !in text) { "Shader metadata must be UTF-8: ${file.name}" }
    return text
  }

  companion object {
    private val key = Regex("[A-Za-z0-9_]+")
    private val setting = Regex("""([A-Za-z0-9_]+)\s*=\s*(?:"([^"]*)"|([^#]*?))\s*(?:#.*)?""")
    private val reference = Regex("""#reference\s+"([^"]+)"\s*(?:#.*)?""")
    private val include = Regex("""#(include|pragma include_optional)\s+"([^"]+)"\s*(?://.*)?""")
    private val shader = Regex("shader[0-9]+")
    private val imageExtensions = setOf("png", "jpg", "jpeg", "tga", "bmp", "ppm", "webp", "dds")
    private val shaderExtensions = setOf("slang", "inc", "glsl", "h", "inl")
  }
}
