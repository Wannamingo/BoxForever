package com.rfandango.haku_x.data

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties

/**
 * A game's savestates (the native core's, native/state): ten slots, each a
 * state file and the frame on screen when it was saved. Kept by the game's
 * key (GameOverrides.gameKey: its title ID and version), so the library and
 * the running game find the same ones however the game was started.
 *
 * discUri: the disc's URI as the game was started with it; the first states
 * were kept by its hash, and those move here the first time this store is
 * made for the game.
 */
class SaveStateStore(context: Context, internal val gameKey: String, discUri: String? = null) {
  private val root = root(context)
  internal val dir = File(root, folder(gameKey))
  internal fun <T> locked(operation: () -> T): T = locked(root, operation)

  init {
    if (discUri != null) adoptLegacy(File(root, hash(discUri)))
  }

  fun state(slot: Int) = File(dir, "slot$slot.hxs")
  fun thumb(slot: Int) = File(dir, "slot$slot.jpg")
  internal fun occupied(slot: Int) = state(slot).exists() || thumb(slot).exists() || slotMetadata(dir, slot).exists()

  /** The slots holding a state. */
  fun saved(): List<Int> = (listOf(AUTO_SLOT, QUICK_SLOT) + (1..SLOTS)).filter { state(it).isFile }

  /** The latest completed state across automatic, quick and manual slots. */
  fun latest(): SavedState? = latestIn(dir)?.let { it.copy(metadata = metadata(it.slot)) }

  data class SlotMetadata(val name: String = "", val isProtected: Boolean = false) {
    fun label(context: Context, slot: Int): String {
      val label = name.ifEmpty { SaveStateStore.label(context, slot) }
      val marked = if (name.isNotEmpty() && slot == CLOUD_SLOT)
        context.getString(com.rfandango.haku_x.R.string.state_cloud_slot_named, label) else label
      return if (isProtected) context.getString(com.rfandango.haku_x.R.string.ux_slot_protected, marked) else marked
    }
  }

  fun metadata(slot: Int) = metadataIn(dir, slot)

  fun setMetadata(slot: Int, name: String, protect: Boolean): Boolean = locked(root) {
    if (slot !in 1..SLOTS || !state(slot).isFile) return@locked false
    val temporary = File.createTempFile("slot$slot-", ".tmp", dir)
    try {
      temporary.outputStream().use { out ->
        Properties().apply {
          setProperty("name", name.trim().take(80))
          setProperty("protected", protect.toString())
        }.store(out, null)
        out.fd.sync()
      }
      Files.move(temporary.toPath(), slotMetadata(dir, slot).toPath(),
        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      true
    } finally {
      temporary.delete()
    }
  }

  fun <T> writeIfUnprotected(slot: Int, block: () -> T): T? = locked(root) {
    if (metadata(slot).isProtected) null else block()
  }

  data class SavedState(val slot: Int, val modifiedAt: Long, val metadata: SlotMetadata = SlotMetadata())

  /** Where a slot's files go (made on first use). */
  fun prepare() {
    dir.mkdirs()
  }

  /**
   * A slot's state and frame go. The game's cache copies (blobs/: what its
   * states' cache drives held, one copy per content) go with its last state;
   * with states left, the next save drops the copies none of them uses.
   */
  fun delete(slot: Int, beforeDelete: (() -> Unit)? = null): Boolean = locked(root) {
    if (metadata(slot).isProtected) return@locked false
    beforeDelete?.invoke()
    if (!deleteSlot(dir, slot)) return@locked false
    if (saved().isEmpty()) File(dir, "blobs").deleteRecursively()
    true
  }

  /** States kept by the disc URI's hash: their slots move here (newer wins). */
  private fun adoptLegacy(old: File) {
    if (old == dir || !old.isDirectory) return
    locked(root) {
      dir.mkdirs()
      var pending = false
      for (slot in 1..SLOTS) {
        val s = File(old, "slot$slot.hxs")
        if (!s.isFile) continue
        if (metadata(slot).isProtected || metadataIn(old, slot).isProtected) {
          pending = true
          continue
        }
        if (!state(slot).isFile || s.lastModified() > state(slot).lastModified()) {
          if (s.renameTo(state(slot))) {
            File(old, "slot$slot.jpg").let { if (it.isFile) it.renameTo(thumb(slot)) }
            Log.i(TAG, "savestate slot $slot moved from ${old.name} to ${dir.name}")
          } else pending = true
        }
      }
      if (!pending) {
        old.listFiles()?.forEach { it.delete() }
        old.delete()
      }
    }
  }

  companion object {
    internal fun root(context: Context) = File(context.filesDir, "native/states")
    const val SLOTS = 10
    const val AUTO_SLOT = 0
    const val CLOUD_SLOT = 1
    const val QUICK_SLOT = 11
    private val processLock = Any()

    internal fun <T> locked(states: File, operation: () -> T): T = synchronized(processLock) {
      val lock = File(states.parentFile!!.parentFile!!, ".boxforever-state-slots.lock")
      lock.parentFile!!.mkdirs()
      RandomAccessFile(lock, "rw").use { file ->
        file.channel.lock().use { operation() }
      }
    }

    private fun slotMetadata(dir: File, slot: Int) = File(dir, "slot$slot.properties")

    private fun metadataIn(dir: File, slot: Int): SlotMetadata {
      if (slot !in 1..SLOTS || !File(dir, "slot$slot.hxs").isFile) return SlotMetadata()
      val file = slotMetadata(dir, slot)
      if (!file.exists()) return SlotMetadata()
      return try {
        val data = Properties().apply { file.inputStream().use(::load) }
        SlotMetadata(data.getProperty("name", "").take(80), data.getProperty("protected") != "false")
      } catch (_: java.io.IOException) {
        SlotMetadata(isProtected = true)
      } catch (_: IllegalArgumentException) {
        SlotMetadata(isProtected = true)
      }
    }

    internal fun protectedCount(dir: File) = (1..SLOTS).count { metadataIn(dir, it).isProtected }

    internal fun clearUnprotected(dir: File) = locked(dir.parentFile!!) {
      val kept = protectedCount(dir)
      for (slot in AUTO_SLOT..QUICK_SLOT) {
        if (!metadataIn(dir, slot).isProtected) deleteSlot(dir, slot)
      }
      if (dir.listFiles()?.none { it.extension == "hxs" } == true) {
        File(dir, "blobs").deleteRecursively()
      }
      kept
    }

    private fun deleteSlot(dir: File, slot: Int): Boolean {
      val state = File(dir, "slot$slot.hxs")
      if (state.exists() && !state.delete()) return false
      File(dir, "slot$slot.jpg").delete()
      slotMetadata(dir, slot).delete()
      return true
    }

    internal fun latestIn(directory: File): SavedState? =
      (listOf(AUTO_SLOT, QUICK_SLOT) + (1..SLOTS)).mapNotNull { slot ->
        val file = File(directory, "slot$slot.hxs")
        if (file.isFile && file.length() > 0) SavedState(slot, file.lastModified()) else null
      }.maxByOrNull { it.modifiedAt }

    fun label(context: Context, slot: Int) = when (slot) {
      AUTO_SLOT -> context.getString(com.rfandango.haku_x.R.string.exp_auto_slot)
      CLOUD_SLOT -> context.getString(com.rfandango.haku_x.R.string.state_cloud_slot_label)
      QUICK_SLOT -> context.getString(com.rfandango.haku_x.R.string.exp_quick_slot)
      else -> context.getString(com.rfandango.haku_x.R.string.state_slot, slot)
    }
    private const val TAG = "hakuX-library"

    /** The slot a state file is (state's slot<N>.hxs), or null. */
    fun slotOf(path: String): Int? = Regex("""slot(\d+)\.hxs$""").find(path)?.groupValues?.get(1)?.toIntOrNull()

    /** A folder name for a key: as it is when it can be ("4D53004B.1"), else hashed. */
    private fun folder(key: String): String =
      if (key.matches(Regex("[A-Za-z0-9._-]{1,64}"))) key else hash(key)

    private fun hash(s: String): String {
      val d = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
      return d.take(8).joinToString("") { "%02x".format(it) }
    }
  }
}
