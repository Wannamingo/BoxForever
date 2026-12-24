package com.rfandango.haku_x.data

private val addressLine = Regex(
  """(0[xX][0-9a-fA-F]+|[0-9]+)\s*:\s*((?:[0-9a-fA-F]{2}\s*)+)(?:->\s*((?:[0-9a-fA-F]{2}\s*)+))?""",
)

private data class AddressPatch(val address: Long, val original: ByteArray?, val replacement: ByteArray)

private fun parseAddress(line: String): AddressPatch? {
  val match = addressLine.matchEntire(line.substringBefore('#').trim()) ?: return null
  val addressText = match.groupValues[1]
  val address = when {
    addressText.startsWith("0x", true) -> addressText.drop(2).toLongOrNull(16)
    addressText.length > 1 && addressText.startsWith('0') -> addressText.toLongOrNull(8)
    else -> addressText.toLongOrNull()
  } ?: return null
  fun bytes(text: String) = text.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
  val first = bytes(match.groupValues[2])
  val last = match.groups[3]?.value?.let(::bytes)
  if (first.size !in 1..256 || last != null && last.size != first.size || address > 0x100000000L - first.size) return null
  return AddressPatch(address, first.takeIf { last != null }, last ?: first)
}

/** A mod using checked syntax must have every instruction validated before any file is activated. */
internal fun resolveManagedPatches(mod: ModInfo, image: XbeImage): List<Pair<String, String>>? {
  val result = mutableListOf<Pair<String, String>>()
  for ((file, line) in mod.patches) {
    if (ModFiles.key(file) != "default.xbe") return null
    val parsed = XbePatch.parse(line)
    if (parsed != null) {
      val resolution = parsed.resolve(image) as? XbeResolution.Lines ?: return null
      result += resolution.lines.map { patch -> "default.xbe" to patch }
    } else {
      val raw = parseAddress(line) ?: return null
      val original = image.readAddress(raw.address, raw.replacement.size) ?: return null
      if (raw.original != null && !original.contentEquals(raw.original)) return null
      for (i in original.indices step 64) {
        val end = minOf(i + 64, original.size)
        val before = XbePatch.hex(original.copyOfRange(i, end))
        val after = XbePatch.hex(raw.replacement.copyOfRange(i, end))
        result += "default.xbe" to "0x%08X: %s -> %s".format(raw.address + i, before, after)
      }
    }
  }
  return result
}

private data class PatchRange(val owner: ModInfo, val first: Long, val end: Long)

/** Keep legacy conflict ordering, but refuse partial activation of mods that require checked patches. */
internal fun <T> conflictingManagedMods(
  managed: Set<ModInfo>, active: List<ModInfo>, patches: Map<ModInfo, List<Pair<String, String>>>,
  files: List<ModFile<T>>, preferences: Map<String, String>,
): Set<ModInfo> {
  if (managed.isEmpty()) return emptySet()
  val rejected = mutableSetOf<ModInfo>()
  val contenders = ModFiles.apply(files, preferences)
  val winners = contenders.filter { it.key != null }.associateBy { it.key }
  val managedActive = active.filter { it in managed }
  for (mod in managedActive) {
    if (files.any { it.mod == mod && winners[it.key]?.mod != mod }) rejected += mod
  }
  if ("default.xbe" in winners) rejected.addAll(managedActive)
  val ranges = active.flatMap { mod ->
    patches[mod].orEmpty().filter { ModFiles.key(it.first) == "default.xbe" }.mapNotNull { (_, line) ->
      parseAddress(line)?.let { PatchRange(mod, it.address, it.address + it.replacement.size) }
    }
  }.sortedBy { it.first }
  val pending = ArrayList<PatchRange>()
  for (range in ranges) {
    pending.removeAll { it.end <= range.first }
    for (overlap in pending) {
      if (range.owner in managed) rejected += range.owner
      if (overlap.owner in managed) rejected += overlap.owner
    }
    pending += range
  }
  return rejected
}
