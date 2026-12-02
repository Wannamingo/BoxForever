package com.rfandango.haku_x.data.hdd

import com.rfandango.haku_x.data.SaveStateStore
import com.rfandango.haku_x.data.SlotArchive
import java.io.File
import java.util.Locale

/** Plan imports without writing to the current Xbox disk or slots. */
internal class LegacyMigrationFiles(private val native: File) {
  data class Move(val from: File, val to: File)
  data class Slot(val game: String, val from: Int, val to: Int?, val alreadyPresent: Boolean = false)
  data class Disk(val moves: List<Move>, val imports: Int, val conflicts: List<String>)
  data class Preview(val merge: Disk, val replace: List<Move>, val existingDisk: Boolean,
    val slots: List<Slot>, val slotMoves: List<Move>, val unsupported: Int) {
    val imports get() = slots.count { it.to != null }
  }

  private val hdd = File(native, "hdd")
  private val states = File(native, "states")

  fun preview(archive: Backup.Prepared): Preview {
    val oldDisk = File(archive.stage, "hdd")
    val full = archive.info.kind == "backup"
    val currentDisk = hdd.walkTopDown().any(File::isFile)
    val merge = mergeSaves(if (full) child(oldDisk, "Partition1") else archive.stage)
    val replace = if (!full || !oldDisk.walkTopDown().any(File::isFile)) emptyList() else buildList {
      val original = File(archive.workspace, "original-hdd")
      if (hdd.exists()) add(Move(hdd, original))
      add(Move(oldDisk, hdd))
      if (!archive.info.caches) for (cache in hdd.listFiles().orEmpty().filter { Backup.isCache(it.name) }) {
        add(Move(File(original, cache.name), File(hdd, cache.name)))
      }
    }
    val moves = mutableListOf<Move>()
    val slots = mutableListOf<Slot>()
    var unsupported = 0
    for (source in File(archive.stage, "states").listFiles().orEmpty().sortedBy(File::getName)) {
      val incoming = (0..SaveStateStore.QUICK_SLOT).filter { File(source, "slot$it.hxs").isFile }
      if (incoming.isEmpty()) continue
      val keyed = SlotArchive.gameKey.matches(source.name)
      val legacy = LEGACY_KEY.matches(source.name)
      if (!keyed && !legacy) {
        unsupported += incoming.size
        continue
      }
      val game = if (keyed) source.name.uppercase(Locale.ROOT) else source.name.lowercase(Locale.ROOT)
      val target = child(states, game)
      val occupied = (0..SaveStateStore.QUICK_SLOT).filterTo(mutableSetOf()) { slot ->
        SIDECARS.any { File(target, "slot$slot.$it").exists() }
      }
      val duplicates = incoming.filterTo(mutableSetOf()) { slot ->
        slot in occupied && occupied.any { sameSlot(source, slot, target, it) }
      }
      // Reserve each available original position before using free positions for conflicts.
      val allocation = incoming.filter { it !in occupied }.associateWithTo(mutableMapOf()) { it }
      occupied += allocation.values
      for (slot in incoming.filter { it !in allocation && it !in duplicates }) {
        // Slot 1 is the cloud slot. Only a source slot 1 may fill it.
        val free = (2..SaveStateStore.SLOTS).firstOrNull { it !in occupied }
        if (free != null && !legacy) {
          allocation[slot] = free
          occupied += free
        }
      }
      val references = sortedSetOf<String>()
      val incomingSlots = mutableListOf<Move>()
      for (slot in incoming) {
        val destination = allocation[slot]
        slots += Slot(game, slot, destination, slot in duplicates)
        if (destination == null) continue
        val file = File(source, "slot$slot.hxs")
        references += SlotArchive.references(file, game.takeIf { keyed })
        for (ext in SIDECARS) {
          val original = File(source, "slot$slot.$ext")
          // The automatic and quick slots cannot hold manual-slot metadata.
          if (original.isFile && (ext != "properties" || destination in 1..SaveStateStore.SLOTS)) {
            incomingSlots += Move(original, File(target, "slot$destination.$ext"))
          }
        }
      }
      for (hash in references) {
        val sourceBlob = blob(source, hash) ?: error("A cache file required by an imported slot is missing")
        val current = blob(target, hash)
        if (current == null) {
          moves += Move(sourceBlob, File(target, "blobs/${sourceBlob.name}"))
        } else if (sourceBlob.name == current.name) {
          check(sourceBlob.length() == current.length() && SlotArchive.digest(sourceBlob) == SlotArchive.digest(current)) {
            "An imported slot conflicts with a current cache file"
          }
        }
      }
      moves += incomingSlots
    }
    return Preview(merge, replace, currentDisk, slots, moves, unsupported)
  }

  private fun mergeSaves(source: File): Disk {
    val moves = mutableListOf<Move>()
    val conflicts = mutableListOf<String>()
    var imported = 0
    val drive = child(hdd, "Partition1")
    for (area in listOf("UDATA", "TDATA")) for (title in child(source, area).listFiles().orEmpty().sortedBy(File::getName)) {
      if (!title.isDirectory || !TITLE.matches(title.name)) continue
      val target = child(child(drive, area), title.name)
      if (!target.exists()) {
        moves += Move(title, target)
        imported += if (area == "TDATA") 1 else title.listFiles().orEmpty().count(File::isDirectory)
      } else if (area == "TDATA" || !target.isDirectory) {
        conflicts += "$area/${title.name}"
      } else for (entry in title.listFiles().orEmpty().sortedBy(File::getName)) {
        val destination = child(target, entry.name)
        if (!destination.exists()) {
          moves += Move(entry, destination)
          if (entry.isDirectory) imported++
        } else if (entry.isDirectory || destination.isDirectory) {
          conflicts += "$area/${title.name}/${entry.name}"
        }
      }
    }
    return Disk(moves, imported, conflicts)
  }

  private fun blob(game: File, hash: String) = listOf("$hash.gz", hash)
    .map { File(game, "blobs/$it") }.firstOrNull(File::isFile)

  private fun sameSlot(source: File, from: Int, target: File, to: Int): Boolean =
    SIDECARS.all { ext ->
      val left = File(source, "slot$from.$ext")
      val right = File(target, "slot$to.$ext")
      if (left.isFile) right.isFile && left.length() == right.length() && SlotArchive.digest(left) == SlotArchive.digest(right)
      else !right.exists()
    }

  private fun child(dir: File, name: String): File =
    dir.listFiles()?.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: File(dir, name)

  companion object {
    private val TITLE = Regex("[0-9a-fA-F]{8}")
    private val LEGACY_KEY = Regex("[0-9a-fA-F]{16}")
    private val SIDECARS = listOf("hxs", "jpg", "properties")
  }
}
