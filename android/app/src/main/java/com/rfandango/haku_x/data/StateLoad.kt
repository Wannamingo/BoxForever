package com.rfandango.haku_x.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object StateLoad {
  sealed interface Step
  data class Error(val reason: String) : Step
  data class ConfirmRam(val memory: Int) : Step
  data class Ready(val memory: Int, val quick: Boolean) : Step

  fun warn(header: XboxMemory.StateHeader?, stamp: String?, modified: Long, current: String): Boolean {
    if (header?.version != null) return header.fromOtherBuild(current)
    return stamp != null && stamp.substringAfter(":") == modified.toString() &&
      stamp.substringBefore(":") != current
  }

  fun next(current: Int, required: Int?, accepted: Int?, quick: Boolean, verify: (Int) -> String?): Step {
    val target = required ?: current
    verify(target)?.let { return Error(it) }
    if (target != current && target != accepted) return ConfirmRam(target)
    return Ready(target, quick)
  }

  // Keep the last working checkpoint intact until the replacement passes native verification.
  fun replaceUndo(undo: File, save: (String) -> String?, verify: (String) -> String?): String? {
    val candidate = File.createTempFile("pending-", ".hxs", undo.parentFile)
    try {
      save(candidate.absolutePath)?.let { return it }
      verify(candidate.absolutePath)?.let { return it }
      Files.move(candidate.toPath(), undo.toPath(), StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING)
      return null
    } finally {
      candidate.delete()
    }
  }
}
