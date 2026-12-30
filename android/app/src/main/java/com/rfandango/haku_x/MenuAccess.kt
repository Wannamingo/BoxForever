package com.rfandango.haku_x

import android.content.Context
import android.os.Build
import android.view.InputDevice
import com.rfandango.haku_x.data.Controllers
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.MenuPolicy
import com.rfandango.haku_x.input.KeyboardPad
import com.rfandango.haku_x.input.PadRouter
import java.util.UUID

/** Core-process only. Never copy a hardware confirmation into profiles or settings exports. */
internal class MenuAccess(context: Context, private val game: String) {
  private val proofs = context.getSharedPreferences("verified_menu_devices", Context.MODE_PRIVATE)
  private var verifiedId: Int? = null

  private fun signature(device: InputDevice, pads: PadRouter, experience: GameExperience): String {
    val mapping = listOf(device.id, device.descriptor, device.vendorId, device.productId,
      experience.menuBindingKey, pads.menuMappingKey(device)).joinToString("|")
    return UUID.nameUUIDFromBytes(mapping.toByteArray()).toString()
  }

  private fun eligible(device: InputDevice, pads: PadRouter): Boolean =
    !device.isVirtual && when {
      Controllers.isGameController(device) -> pads.assignment[device.id] == 0
      else -> KeyboardPad.isPhysicalKeyboard(device) || Controllers.supportsMenuChord(device)
    }

  fun confirm(deviceId: Int, pads: PadRouter?, experience: GameExperience) {
    val device = InputDevice.getDevice(deviceId) ?: return
    if (pads == null || !eligible(device, pads)) return
    verifiedId = deviceId
    proofs.edit().putString(game, signature(device, pads, experience)).apply()
  }

  fun removed(deviceId: Int) {
    if (deviceId == verifiedId) {
      verifiedId = null
      proofs.edit().remove(game).apply()
    }
  }

  fun display(pads: PadRouter?, experience: GameExperience): MenuPolicy.Display {
    val mode = MenuPolicy.Mode.entries[experience.options[ExperienceSetting.MENU_MODE]]
    val devices = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
    val touchBridge = devices.any { it.name == "virtual_gamepad" && it.vendorId == 0xabcd && it.productId == 0xabcd }
    fun builtIn(d: InputDevice): Boolean = Controllers.isGameController(d) &&
      ((Build.VERSION.SDK_INT >= 29 && !d.isExternal) ||
        MenuPolicy.bridgedPad(Build.MODEL, touchBridge, d.vendorId, d.productId, d.descriptor))
    val external = Build.VERSION.SDK_INT >= 29 && devices.any {
      it.isExternal && (Controllers.isGameController(it) || Controllers.supportsMenuChord(it)) && !builtIn(it)
    }
    val saved = proofs.getString(game, null)
    val verified = if (pads == null || saved == null) null else devices.firstOrNull {
      eligible(it, pads) && MenuPolicy.matches(signature(it, pads, experience), saved, pads.assignment[it.id])
    }
    verifiedId = verified?.id
    val internalPad = verified != null && builtIn(verified)
    return MenuPolicy.display(mode, external, verified != null, internalPad)
  }
}
