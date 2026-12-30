package com.rfandango.haku_x.data

/** Stable codes in experience-settings.json. Low bits follow PadOut's pressure array. */
internal object ShoulderShortcuts {
  private const val FLAG = 0x10000
  private const val LB = 1 shl 5
  private const val RB = 1 shl 4
  private const val LT = 1 shl 6
  private const val RT = 1 shl 7

  val pairs = buildList {
    add(LB or RB)
    add(LT or RT)
    add(RB or LT)
    add(LB or RT)
    for (shoulder in listOf(LB, RB)) {
      for (face in 0..3) add(shoulder or (1 shl face))
    }
  }.map { FLAG or it }

  private const val LONG = 0x20000
  fun long(code: Int) = code and LONG != 0 && code > 0
  fun encode(bits: Int, hold: Boolean) = FLAG or bits or (if (hold) LONG else 0)
  fun valid(code: Int) = mask(code).countOneBits() in 2..3 && encode(mask(code),long(code)) == code
  fun overlaps(a: Int,b: Int): Boolean {
    if (!valid(a) || !valid(b)) return a == b && a != 0
    val common = mask(a) and mask(b)
    return common == mask(a) || common == mask(b)
  }
  fun conflict(a: HotkeyAction,x:Int,b: HotkeyAction,y:Int):Boolean {
    if(!overlaps(x,y)) return false
    if(!valid(x) || !valid(y) || mask(x)!=mask(y) || long(x)==long(y)) return true
    if(a==HotkeyAction.EXIT_APP || a==HotkeyAction.EXIT_LIBRARY ||
       b==HotkeyAction.EXIT_APP || b==HotkeyAction.EXIT_LIBRARY) return true
    // A continuous command cannot start on short release.
    return if(long(x)) b.held else a.held
  }
  val suggested = mapOf(
    HotkeyAction.EXIT_LIBRARY to pairs[0],
    HotkeyAction.MENU to pairs[1],
    HotkeyAction.QUICK_SAVE to pairs[2],
    HotkeyAction.REWIND_FORWARD to pairs[3],
  )

  val slots = mapOf(
    HotkeyAction.SLOT_PREV to encode(RB or 0x400,false),
    HotkeyAction.SLOT_NEXT to encode(RB or 0x800,false),
    HotkeyAction.QUICK_SAVE to encode(RB or 0x100,false),
    HotkeyAction.QUICK_LOAD to encode(RB or 0x200,false),
  )
  fun mask(code: Int): Int = code and 0xfff

  fun label(code: Int): String {
    val buttons = listOf("LB" to LB, "RB" to RB, "LT" to LT, "RT" to RT,
      "A" to 1, "B" to 2, "X" to 4, "Y" to 8, "↑" to 256, "↓" to 512, "←" to 1024, "→" to 2048)
    return buttons.filter { (_, bit) -> mask(code) and bit != 0 }.joinToString(" + ") { it.first }
  }
}

/** Recognizes both press orders and releases held commands on either button's release. */
internal class ShoulderShortcutGate {
  data class Result(val suppressed: Int, val action: HotkeyAction? = null, val held: Boolean = false)

  private var down = 0
  private var suppressed = 0
  private var activeMask = 0
  private var delayed = false
  private var activeAction: HotkeyAction? = null

  fun update(pressure: IntArray, bindings: Map<HotkeyAction, Int>, enabled: Boolean, dpad: Int = 0): Result {
    var pressed = (dpad and 15) shl 8
    for (index in pressure.indices) {
      val bit = 1 shl index
      val threshold = if (down and bit != 0) 96 else 153
      if (pressure[index] >= threshold) pressed = pressed or bit
    }
    val rising = pressed and down.inv()
    down = pressed
    suppressed = suppressed and pressed
    if (activeMask != 0) {
      if (enabled && pressed and activeMask == activeMask) return Result(suppressed)
      val ending = activeAction?.takeIf { delayed || it.held || it == HotkeyAction.EXIT_LIBRARY || it == HotkeyAction.EXIT_APP }
      activeAction = null
      activeMask = 0
      if (ending != null) return Result(suppressed, ending)
    }
    if (!enabled || rising == 0) return Result(suppressed)
    val binding = bindings.entries.firstOrNull { (_, code) ->
      val mask = ShoulderShortcuts.mask(code)
      pressed and mask == mask && rising and mask != 0
    } ?: return Result(suppressed)
    val chosen=bindings.entries.firstOrNull {
      ShoulderShortcuts.long(it.value) && ShoulderShortcuts.mask(it.value)==ShoulderShortcuts.mask(binding.value)
    } ?: binding
    activeMask = ShoulderShortcuts.mask(chosen.value)
    delayed = ShoulderShortcuts.long(chosen.value)
    activeAction = chosen.key
    suppressed = suppressed or activeMask
    return Result(suppressed, chosen.key, held = true)
  }
}
