package com.rfandango.haku_x

import com.rfandango.haku_x.data.HotkeyAction

internal class GameShortcuts(private val exit:ExitHold,private val command:(HotkeyAction)->Unit,
    private val continuous:(HotkeyAction,Int,Boolean)->Unit) {
  fun cancel()=exit.cancel()
  fun onChord(action:HotkeyAction,device:Int,down:Boolean) {
    when(action) {
      HotkeyAction.EXIT_APP, HotkeyAction.EXIT_LIBRARY ->
        if(down) exit.start { command(action) } else cancel()
      else -> if(action.held) continuous(action,device,down) else if(down) command(action)
    }
  }
}
