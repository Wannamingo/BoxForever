package com.rfandango.haku_x.data

object RenderScale {
  val choices = (2..16).map { it * 0.25f }
  fun parse(text: String?): Float? = text?.toFloatOrNull()?.takeIf { it in choices }
  fun format(value: Float): String = value.toString().removeSuffix(".0")

  // The existing dynamic settings store 1 and 2. Value 3 represents 1.5×.
  val dynamicChoices = listOf(1, 3, 2, 4, 5)
  fun dynamicSteps(setting: Int): Int = when(setting) { 3 -> 6; 4 -> 10; 5 -> 12; else -> setting * 4 }
  fun dynamicScale(setting: Int): Float = dynamicSteps(setting) * 0.25f
}
