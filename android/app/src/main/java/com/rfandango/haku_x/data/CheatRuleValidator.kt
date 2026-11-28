package com.rfandango.haku_x.data

internal object CheatRuleValidator {
  init {
    System.loadLibrary("SDL3")
    System.loadLibrary("hakuxcore")
  }

  @JvmStatic external fun validateInstruction(line: String, nesting: Int): String?
}
