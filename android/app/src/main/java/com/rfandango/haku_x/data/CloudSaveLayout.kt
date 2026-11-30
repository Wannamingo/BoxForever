package com.rfandango.haku_x.data

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Folder names are shared by devices regardless of the app language. */
internal object CloudSaveLayout {
  private val gameFolder = Regex("^(.+) \\[([0-9A-Fa-f]{8}\\.[0-9]+)]$")
  private val slotFolder = Regex("^Slot (\\d{1,2})$")
  private val readableDate = DateTimeFormatter.ofPattern("uuuu-MM-dd HH-mm-ss 'UTC'", Locale.ROOT)
    .withZone(ZoneOffset.UTC)

  fun archiveStem(technicalStem: String, time: Long): String =
    readableDate.format(Instant.ofEpochMilli(time)) + " -- " + technicalStem

  fun technicalName(name: String): String = name.substringAfter(" -- ", name)

  fun gameDirectory(title: String?, gameKey: String): String {
    require(SlotArchive.gameKey.matches(gameKey))
    val clean = title.orEmpty().flatMap { ch ->
      when {
        ch in "/\\\\:" -> listOf(' ', '-', ' ')
        ch in "*?\"<>|" || ch.isISOControl() -> listOf('-')
        else -> listOf(ch)
      }
    }.joinToString("").replace(Regex("\\s+"), " ").take(100)
      .trim { it.isWhitespace() || it == '.' || it == '-' }.ifEmpty { "Xbox" }
    return "$clean [$gameKey]"
  }

  fun game(directory: String): Pair<String, String>? =
    gameFolder.matchEntire(directory)?.let { it.groupValues[1] to it.groupValues[2] }

  fun slotDirectory(slot: Int): String {
    require(slot in SaveStateStore.AUTO_SLOT..SaveStateStore.QUICK_SLOT)
    return "Slot $slot"
  }

  fun slot(directory: String): Int? =
    slotFolder.matchEntire(directory)?.groupValues?.get(1)?.toIntOrNull()
      ?.takeIf { it in SaveStateStore.AUTO_SLOT..SaveStateStore.QUICK_SLOT }
}
