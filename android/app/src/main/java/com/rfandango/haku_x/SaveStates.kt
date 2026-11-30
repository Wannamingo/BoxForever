package com.rfandango.haku_x

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.rfandango.haku_x.data.SaveStateStore
import java.text.DateFormat
import java.util.Date

/**
 * The running game's savestates (push-buffer mode, native/state): the
 * menu's Save state and Load state over the game's ten slots
 * (SaveStateStore). Saving goes through the core (nativeSaveState, off the
 * UI thread: about a frame and the write); loading starts the core again
 * into the state (RelaunchActivity with the state's path), its frame held
 * meanwhile. Load state's list deletes states too.
 */
class SaveStates(
  private val activity: NativeCoreActivity,
  gameKey: String,
  private val title: String,
  /** The disc's URI as the game was started (the first states were kept by it). */
  discUri: String?,
  /** Dialogs the game stays stopped under (NativeCoreActivity.showMenuDialog). */
  private val showDialog: (AlertDialog.Builder) -> AlertDialog,
  /** The frame on screen (null: none could be copied). */
  private val captureFrame: ((Bitmap?) -> Unit) -> Unit,
) {
  private val store = SaveStateStore(activity, gameKey, discUri)

  fun state(slot: Int) = store.state(slot)

  /** The slots for Save state (all of them) or Load state (the saved ones). */
  fun showSlots(save: Boolean) {
    val slots = if (save) (1..SaveStateStore.SLOTS).toMutableList() else store.saved().toMutableList()
    if (slots.isEmpty()) {
      Toast.makeText(activity, R.string.state_none, Toast.LENGTH_SHORT).show()
      return
    }
    val adapter = SlotAdapter(slots, deletable = !save)
    val dialog = showDialog(
      AlertDialog.Builder(activity)
        .setTitle(if (save) R.string.overlay_menu_save_state else R.string.overlay_menu_load_state)
        .setAdapter(adapter) { _, i -> if (save) save(slots[i]) else load(slots[i]) }
        .setNegativeButton(android.R.string.cancel, null)
    )
    adapter.dialog = dialog
    dialog.listView.setOnItemLongClickListener { _, _, position, _ ->
      val slot = slots[position]
      if (!store.state(slot).isFile || !com.rfandango.haku_x.data.SlotArchive.gameKey.matches(store.gameKey)) {
        false
      } else {
        share(slot)
        true
      }
    }
    /* a controller's X (or Delete) deletes the slot it's on: the row's delete button takes no focus */
    dialog.listView.setOnKeyListener { list, code, event ->
      val index = (list as AdapterView<*>).selectedItemPosition
      if (index == AdapterView.INVALID_POSITION) return@setOnKeyListener false
      when {
        code == KeyEvent.KEYCODE_BUTTON_Y -> {
          if (event.action == KeyEvent.ACTION_UP) adapter.edit(adapter.getItem(index))
          true
        }
        !save && code in DELETE_KEYS -> {
          if (event.action == KeyEvent.ACTION_UP) adapter.delete(adapter.getItem(index))
          true
        }
        else -> false
      }
    }
  }

  fun save(slot: Int, onComplete: ((Boolean) -> Unit)? = null) {
    store.prepare()
    val progress = showDialog(
      AlertDialog.Builder(activity)
        .setView(BusyView(activity, activity.getString(R.string.exp_state_saving, SaveStateStore.label(activity, slot))).view)
        .setCancelable(false)
    )
    Thread {
      val err = runCatching {
        store.writeIfUnprotected(slot) {
          NativeCoreActivity.nativeSaveState(store.state(slot).absolutePath).orEmpty()
        } ?: activity.getString(R.string.ux_slot_blocked)
      }.getOrElse { it.message ?: activity.getString(R.string.state_save_failed_title) }.ifEmpty { null }
      activity.runOnUiThread {
        if (err != null) {
          progress.dismiss()
          if (onComplete != null) { onComplete(false); return@runOnUiThread }
          showDialog(
            AlertDialog.Builder(activity)
              .setTitle(R.string.state_save_failed_title)
              .setMessage(err)
              .setPositiveButton(android.R.string.ok, null)
          )
          return@runOnUiThread
        }
        /* the frame the state shows: the game stopped on it again */
        captureFrame { frame ->
          Thread {
            if (frame != null) {
              runCatching { store.thumb(slot).outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
              frame.recycle()
            }
            com.rfandango.haku_x.data.CloudSaves.saved(activity, store, slot, title)
            activity.runOnUiThread {
              progress.dismiss()
              Toast.makeText(activity, activity.getString(R.string.exp_state_saved, SaveStateStore.label(activity, slot)), Toast.LENGTH_SHORT).show()
              onComplete?.invoke(true)
            }
          }.start()
        }
      }
    }.start()
  }

  private fun share(slot: Int) {
    val progress = showDialog(AlertDialog.Builder(activity).setCancelable(false)
      .setView(BusyView(activity, activity.getString(R.string.state_share_preparing)).view))
    Thread {
      val result = runCatching { com.rfandango.haku_x.data.SlotArchive.shareFile(activity, store, slot) }
      activity.runOnUiThread {
        if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
        progress.dismiss()
        runCatching {
          activity.startActivity(com.rfandango.haku_x.data.SlotArchive.shareIntent(
            activity, result.getOrThrow(), activity.getString(R.string.state_share)))
        }.onFailure {
          Toast.makeText(activity, R.string.state_archive_error, Toast.LENGTH_LONG).show()
        }
      }
    }.start()
  }

  fun load(slot: Int) {
    val file = store.state(slot)
    Thread {
      val current = activity.runningRamMb()
      val required = com.rfandango.haku_x.data.XboxMemory.savedRamMb(file)
      val otherMemory = required?.takeIf { it != current }
      val err = if (otherMemory == null) NativeCoreActivity.nativeStateCheck(file.absolutePath) else null
      activity.runOnUiThread {
        if (otherMemory != null) {
          showDialog(AlertDialog.Builder(activity)
            .setTitle(R.string.state_memory_title)
            .setMessage(activity.getString(R.string.state_memory_message, otherMemory, current))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(activity.getString(R.string.state_load_with_memory, otherMemory)) { _, _ ->
              loadChecked(slot, otherMemory)
            })
          return@runOnUiThread
        }
        if (err != null) {
          showDialog(
            AlertDialog.Builder(activity)
              .setTitle(R.string.state_load_failed_title)
              .setMessage(err)
              .setPositiveButton(android.R.string.ok, null)
          )
          return@runOnUiThread
        }
        loadChecked(slot, current)
      }
    }.start()
  }

  private fun loadChecked(slot: Int, memory: Int) {
    val held = RelaunchActivity.heldFrame(activity)
    runCatching { store.thumb(slot).copyTo(held, overwrite = true) }.onFailure { held.delete() }
    activity.restartInto(store.state(slot).absolutePath, memory)
  }

  /** Deletes a slot's state once confirmed; then onDeleted. */
  private fun confirmDelete(slot: Int, onDeleted: () -> Unit) {
    showDialog(
      AlertDialog.Builder(activity)
        .setTitle(R.string.state_delete_title)
        .setMessage(activity.getString(R.string.state_delete_message, slot))
        .setPositiveButton(R.string.state_delete) { _, _ ->
          if (store.delete(slot)) onDeleted()
          else Toast.makeText(activity, R.string.ux_slot_blocked, Toast.LENGTH_SHORT).show()
        }
        .setNegativeButton(android.R.string.cancel, null)
    )
  }

  private fun dp(v: Int) =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), activity.resources.displayMetrics).toInt()

  /** A slot: its frame, its number and when it was saved (or empty); Load state's with a delete button. */
  private inner class SlotAdapter(private val slots: MutableList<Int>, private val deletable: Boolean) : BaseAdapter() {
    private val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    var dialog: AlertDialog? = null

    override fun getCount() = slots.size
    override fun getItem(i: Int) = slots[i]
    override fun getItemId(i: Int) = slots[i].toLong()

    override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
      val slot = slots[i]
      val pad = dp(8)
      val row = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), pad, dp(8), pad)
      }
      val image = ImageView(activity).apply {
        layoutParams = LinearLayout.LayoutParams(dp(96), dp(72))
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(Color.DKGRAY)
        store.thumb(slot).takeIf { it.exists() }?.let { f ->
          BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = 4 })?.let(::setImageBitmap)
        }
      }
      val file = store.state(slot)
      val text = TextView(activity).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setPadding(dp(16), 0, 0, 0)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        text = store.metadata(slot).label(activity, slot) + "\n" +
          if (file.exists()) format.format(Date(file.lastModified())) else activity.getString(R.string.state_empty)
      }
      row.addView(image)
      row.addView(text)
      if (file.isFile && slot in 1..SaveStateStore.SLOTS) {
        row.addView(ImageView(activity).apply {
          setImageResource(android.R.drawable.ic_menu_edit)
          contentDescription = activity.getString(R.string.ux_slot_edit)
          setPadding(pad, pad, pad, pad)
          isFocusable = false
          setOnClickListener { edit(slot) }
        })
      }
      if (deletable && !store.metadata(slot).isProtected) {
        row.addView(ImageView(activity).apply {
          setImageResource(android.R.drawable.ic_menu_delete)
          contentDescription = activity.getString(R.string.state_delete)
          setPadding(pad, pad, pad, pad)
          isFocusable = false
          setOnClickListener { delete(slot) }
        })
      }
      return row
    }

    fun edit(slot: Int) {
      if (slot !in 1..SaveStateStore.SLOTS || !store.state(slot).isFile) return
      val current = store.metadata(slot)
      val name = android.widget.EditText(activity).apply {
        hint = activity.getString(R.string.ux_slot_name)
        setSingleLine(true)
        filters = arrayOf(android.text.InputFilter.LengthFilter(80))
        setText(current.name)
      }
      val protect = android.widget.CheckBox(activity).apply {
        text = activity.getString(R.string.ux_slot_protect)
        isChecked = current.isProtected
      }
      val fields = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), 0)
        addView(name)
        addView(protect)
      }
      showDialog(AlertDialog.Builder(activity).setTitle(R.string.ux_slot_edit).setView(fields)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          if (runCatching { store.setMetadata(slot, name.text.toString(), protect.isChecked) }.getOrDefault(false)) {
            notifyDataSetChanged()
          } else Toast.makeText(activity, R.string.extra_save_failed, Toast.LENGTH_SHORT).show()
        }.setNegativeButton(android.R.string.cancel, null))
    }

    fun delete(slot: Int) {
      if (store.metadata(slot).isProtected) {
        Toast.makeText(activity, R.string.ux_slot_blocked, Toast.LENGTH_SHORT).show()
        return
      }
      confirmDelete(slot) {
        slots.remove(slot)
        if (slots.isEmpty()) dialog?.dismiss() else notifyDataSetChanged()
      }
    }
  }

  private companion object {
    val DELETE_KEYS = setOf(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL)
  }
}
