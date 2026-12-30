package com.rfandango.haku_x

import android.app.AlertDialog
import android.os.Handler
import android.widget.Toast
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeGetFrameShown
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeStatesAvailable
import com.rfandango.haku_x.NativeCoreActivity.Companion.nativeTakeStateRequest
import com.rfandango.haku_x.data.ExperienceSetting
import com.rfandango.haku_x.data.ExperienceStore
import com.rfandango.haku_x.data.SaveStateStore

/** Coordinates slot UI, debug requests, periodic saves and the exit barrier. */
internal class SaveStateController(
  private val activity: NativeCoreActivity,
  handler: Handler,
  private val gameKey: () -> String,
  private val showMenuDialog: (AlertDialog.Builder) -> AlertDialog,
  private val canAutoSave: () -> Boolean,
  createSlots: () -> SaveStates,
) {
  private val saveStates by lazy(createSlots)
  private val stateLock = Any()
  var exitSaving = false
    private set

  fun <T> exclusive(operation: () -> T): T = synchronized(stateLock, operation)

  fun recovery() = saveStates.recovery()
  fun showSlots(save: Boolean) {
    if (nativeStatesAvailable()) saveStates.showSlots(save)
  }

  private val slotPrefs = activity.getSharedPreferences("quick_slot_selection",0)
  private var activeSlot = slotPrefs.getInt(gameKey(), SaveStateStore.QUICK_SLOT)
    .takeIf { it in 1..SaveStateStore.QUICK_SLOT } ?: SaveStateStore.QUICK_SLOT

  fun move(delta: Int, afterSave: Boolean = false) {
    if (!nativeStatesAvailable() || exitSaving) return
    var slot = activeSlot
    val count = if (afterSave) SaveStateStore.SLOTS else SaveStateStore.QUICK_SLOT
    repeat(count) {
      slot = com.rfandango.haku_x.data.PlayControls.nextSlot(slot,delta,count)
      if (!afterSave || (slot != activeSlot && !saveStates.protectedSlot(slot))) {
        activeSlot = slot
        slotPrefs.edit().putInt(gameKey(),slot).apply()
        saveStates.preview(slot)
        return
      }
    }
    Toast.makeText(activity,R.string.bf_slot_full,Toast.LENGTH_SHORT).show()
  }

  fun quick(save: Boolean) {
    if (!nativeStatesAvailable() || exitSaving) return
    val slot = activeSlot
    when {
      save -> saveStates.save(slot, quick=true, savedQuick={
        if (slot == activeSlot && ExperienceStore(activity).effective(gameKey()).enabled(ExperienceSetting.SLOT_ADVANCE))
          move(1,true)
      })
      saveStates.state(slot).isFile -> saveStates.load(slot,quick=true)
      else -> saveStates.preview(slot)
    }
  }

  private val periodic = SessionTimer(handler) {
    if (!exitSaving && canAutoSave() && nativeStatesAvailable() && nativeGetFrameShown())
      saveStates.save(SaveStateStore.AUTO_SLOT)
  }

  private val requests = SessionTimer(handler) {
    val request = nativeTakeStateRequest()?.let { SlotRequest.parse(it) }
    if (request != null && nativeStatesAvailable()) {
      if (request.save) saveStates.save(request.slot)
      else if (saveStates.state(request.slot).exists()) saveStates.load(request.slot)
    }
  }

  fun resume(minutes: Int) {
    periodic.start(minutes.coerceIn(0, 30) * 60_000L)
    if (BuildConfig.DEBUG) requests.start(500L)
  }

  fun pause() {
    periodic.stop()
    requests.stop()
  }

  fun beforeExit(fatalShown: Boolean, exit: () -> Unit) {
    if (exitSaving) return
    val options = ExperienceStore(activity).effective(gameKey())
    if (!fatalShown && nativeStatesAvailable() && nativeGetFrameShown() && options.enabled(ExperienceSetting.AUTO_SAVE)) {
      exitSaving = true
      saveStates.save(SaveStateStore.AUTO_SLOT) { saved ->
        if (saved) exit() else {
          exitSaving = false
          showMenuDialog(AlertDialog.Builder(activity).setTitle(R.string.state_save_failed_title)
            .setMessage(R.string.exp_auto_failed)
            .setPositiveButton(R.string.exp_exit_without_save) { _, _ -> exit() }
            .setNegativeButton(android.R.string.cancel, null))
        }
      }
    } else exit()
  }
}

internal data class SlotRequest(val save: Boolean, val slot: Int) {
  companion object {
    fun parse(text: String): SlotRequest? {
      val slot = text.substringAfter(':').toIntOrNull()?.takeIf { it in 1..SaveStateStore.SLOTS } ?: return null
      return when (text.substringBefore(':')) {
        "save" -> SlotRequest(true, slot)
        "load" -> SlotRequest(false, slot)
        else -> null
      }
    }
  }
}
