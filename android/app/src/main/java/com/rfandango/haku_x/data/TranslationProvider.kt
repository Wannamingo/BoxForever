package com.rfandango.haku_x.data

/** Values 0 and 1 already occur in global and per-game profiles and backups. */
internal enum class TranslationProvider(val id: Int, val logName: String) {
  OPUS(0, "opus"), SAVED(1, "saved"), GOOGLE(2, "google");

  fun cacheScope(pair: String) = if (this == GOOGLE) "google-v1/$pair" else "opus-qa5/$pair"

  companion object {
    fun from(id: Int) = entries.firstOrNull { it.id == id } ?: OPUS
  }
}

internal val ExperienceOptions.translationProvider: TranslationProvider
  get() = TranslationProvider.from(this[ExperienceSetting.TEXT_ENGINE])
