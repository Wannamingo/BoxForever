package com.rfandango.haku_x.data

import java.io.File
import java.util.UUID

/** Session-only snapshots in the app cache, separate from the user's save slots. */
internal class RewindHistory(cache: File, val id: String = UUID.randomUUID().toString()) {
  init { require(sessionId.matches(id)) }

  private val root = File(cache, "game-rewind")
  private val directory = File(root, id)

  data class Point(val timeMs: Long, val state: File) {
    val preview get() = state.resolveSibling("${state.nameWithoutExtension}.jpg")

    fun delete() {
      check(!state.exists() || state.delete())
      preview.delete()
    }
  }

  fun point(timeMs: Long) = Point(timeMs, File(directory, "$timeMs.hxs"))

  fun restoredPoint(path: String?): Point? {
    val file = path?.let(::File) ?: return null
    val timeMs = file.nameWithoutExtension.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    return point(timeMs).takeIf { it.state == file && file.isFile }
  }

  fun prepare() {
    check(directory.isDirectory || directory.mkdirs())
  }

  fun discardStale() {
    root.listFiles().orEmpty().filter { it.name != id && sessionId.matches(it.name) }
      .forEach { it.deleteRecursively() }
  }

  fun hasSpace() = directory.usableSpace >= MIN_FREE_BYTES

  fun clear() { directory.deleteRecursively() }

  fun missingBlobs(point: Point): Boolean {
    val blobs = File(directory, "blobs")
    return SlotArchive.references(point.state, null).any { hash ->
      !File(blobs, "$hash.gz").isFile && !File(blobs, hash).isFile
    }
  }

  fun trim(timeMs: Long, cutFuture: Boolean = false): List<Point> {
    val points = directory.listFiles().orEmpty().mapNotNull { file ->
      file.nameWithoutExtension.toLongOrNull()?.takeIf { file.extension == "hxs" && it >= 0 }
        ?.let { Point(it, file) }
    }.sortedBy(Point::timeMs)
    val kept = points.filter { it.timeMs >= timeMs - WINDOW_MS && (!cutFuture || it.timeMs <= timeMs) }
      .takeLast(MAX_POINTS).toMutableList()
    (points - kept.toSet()).forEach(Point::delete)

    val blobs = File(directory, "blobs")
    val refs = kept.associateWith { SlotArchive.references(it.state, null) }
    fun usedBytes(): Long {
      val hashes = kept.flatMap { refs.getValue(it) }.toSet()
      var size = 0L
      for (file in blobs.listFiles().orEmpty()) {
        if (blobName.matches(file.name) && file.name.substringBefore('.') !in hashes) file.delete()
        size += file.length()
      }
      return size + kept.sumOf { it.state.length() + it.preview.length() }
    }
    while (usedBytes() > MAX_BYTES && kept.isNotEmpty()) kept.removeAt(0).delete()
    return kept
  }

  companion object {
    val sessionId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
    private val blobName = Regex("[0-9a-f]{32}(\\.gz)?")
    const val WINDOW_MS = 12_500L
    const val MAX_POINTS = 5
    private const val MAX_BYTES = 192L * 1024 * 1024
    private const val MIN_FREE_BYTES = 256L * 1024 * 1024
  }
}
