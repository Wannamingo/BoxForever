package com.rfandango.haku_x

/** Translation pairs use English as their pivot. A completed transfer alone
 * cannot authorize OCR. The installed model inventory must agree. */
internal class ModelPlan(val source: String, val target: String = "ru") {
  fun missing(installed: Set<String>) = if (source == target) emptyList() else listOf(target, source).distinct()
    .filter { it != "en" && it !in installed }

  fun decide(installed: Set<String>, approved: Boolean, attempted: Set<String>): Action {
    val missing = missing(installed)
    return when {
      missing.isEmpty() -> Action.Ready
      !approved -> Action.Confirm
      missing.first() in attempted -> Action.Incomplete
      else -> Action.Download(missing.first())
    }
  }

  sealed interface Action {
    data object Ready : Action
    data object Confirm : Action
    data object Incomplete : Action
    data class Download(val code: String) : Action
  }
}
