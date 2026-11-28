package com.rfandango.haku_x.data

internal data class ModFile<T>(val mod: ModInfo, val path: String, val value: T) {
  val key = ModFiles.key(path)
}

data class ModFileConflict(
  val key: String,
  val path: String,
  val providers: List<ModInfo>,
  val preferred: String?,
) {
  val active: ModInfo get() = providers.lastOrNull { it.id == preferred } ?: providers.last()
  val automatic: ModInfo get() = providers.last()
}

internal object ModFiles {
  /** XDVDFS uses the same path for either slash and for either ASCII case. */
  fun key(path: String): String? = path.split('/', '\\').filter { it.isNotEmpty() }
    .joinToString("/") { segment -> segment.map { if (it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("") }
    .takeIf { it.isNotEmpty() && it.toByteArray(Charsets.UTF_8).size <= 255 }

  fun <T> conflicts(files: List<ModFile<T>>, preferences: Map<String, String>): List<ModFileConflict> =
    files.filter { it.key != null }.groupBy { it.key!! }.mapNotNull { (key, entries) ->
      val providers = entries.map { it.mod }.distinctBy { it.id }
      if (providers.size < 2) null else ModFileConflict(
        key, entries.last().path.replace('\\', '/'), providers,
        preferences[key]?.takeIf { preferred -> providers.any { it.id == preferred } },
      )
    }.sortedBy { it.key }

  /** Keep the core's existing insertion order when no eligible override is set. */
  fun <T> apply(files: List<ModFile<T>>, preferences: Map<String, String>): List<ModFile<T>> {
    if (preferences.isEmpty()) return files
    val selected = files.filter { it.key != null && preferences[it.key] == it.mod.id }
      .associate { it.key!! to it.mod.id }
    return files.filter { entry -> selected[entry.key]?.let { it == entry.mod.id } ?: true }
  }
}
