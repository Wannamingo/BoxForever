package com.rfandango.haku_x

import com.rfandango.haku_x.data.StateLoad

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
import com.rfandango.haku_x.data.PlayOptions
import com.rfandango.haku_x.data.XboxMemory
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

  private val history=StateHistory(activity,store,showDialog)
  fun recovery() = history.show { load(it) }

  fun state(slot: Int) = store.state(slot)
  fun protectedSlot(slot:Int) = store.metadata(slot).isProtected
  private var banner: LinearLayout? = null
  fun preview(slot: Int) {
    val host = activity.findViewById<android.widget.FrameLayout>(android.R.id.content) ?: return
    banner?.let { host.removeView(it) }
    val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    val label = TextView(activity).apply {
      setTextColor(Color.WHITE)
      textSize = 15f
      setPadding(dp(10),0,dp(6),0)
      text = SaveStateStore.label(activity,slot)
    }
    val card = LinearLayout(activity).apply {
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(8),dp(8),dp(8),dp(8))
      background = android.graphics.drawable.GradientDrawable().apply {
        setColor(0xe6202329.toInt())
        cornerRadius = dp(14).toFloat()
      }
      addView(image,dp(96),dp(60))
      addView(label)
    }
    banner = card
    host.addView(card,android.widget.FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.CENTER_HORIZONTAL)
      .apply { topMargin=dp(18) })
    card.postDelayed({
      if (banner === card) { host.removeView(card); banner=null }
    },2600)
    java.util.concurrent.ForkJoinPool.commonPool().execute {
      val file = store.state(slot)
      val exists = file.isFile
      val thumb = store.thumb(slot)
      val bitmap = if (exists && thumb.isFile) runCatching {
        BitmapFactory.decodeFile(thumb.path,BitmapFactory.Options().apply { inSampleSize=4 })
      }.getOrNull() else null
      val meta = store.metadata(slot)
      val time = if (exists) DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(file.lastModified()))
        else activity.getString(R.string.bf_slot_empty)
      activity.runOnUiThread {
        if (banner !== card || activity.isDestroyed) { bitmap?.recycle(); return@runOnUiThread }
        if (bitmap == null) image.visibility=View.GONE else image.setImageBitmap(bitmap)
        label.text = meta.label(activity,slot) + (if (meta.isProtected) " · "+activity.getString(R.string.bf_slot_protected) else "") + "\n" + time
      }
    }
  }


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

  fun save(slot: Int, quick: Boolean = false, savedQuick: (() -> Unit)? = null, onComplete: ((Boolean) -> Unit)? = null) {
    store.prepare()
    val progress = showDialog(
      AlertDialog.Builder(activity)
        .setView(BusyView(activity, activity.getString(R.string.exp_state_saving, SaveStateStore.label(activity, slot))).view)
        .setCancelable(false)
    )
    Thread {
      val err = runCatching {
        store.writeIfUnprotected(slot) {
          if ((quick || slot==SaveStateStore.QUICK_SLOT) && PlayOptions(activity).get("versions")==1) history.archiveLocked(slot,"quick")
          com.rfandango.haku_x.data.StorageBudget.checkSpace(activity,activity.runningRamMb()*1048576L)
          val path=store.state(slot).absolutePath
          val result=activity.saveCoreState(path) ?: activity.checkCoreState(path)
          if (result==null) activity.getSharedPreferences("core_versions",0).edit()
            .putString(store.gameKey+"/"+slot,BuildConfig.VERSION_NAME+":"+store.state(slot).lastModified()).apply()
          result.orEmpty()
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
              if((quick || slot==SaveStateStore.QUICK_SLOT) && PlayOptions(activity).get("vibrate")==1)
                activity.getSystemService(android.os.Vibrator::class.java)?.vibrate(
                  android.os.VibrationEffect.createOneShot(55,android.os.VibrationEffect.DEFAULT_AMPLITUDE))
              onComplete?.invoke(true)
              savedQuick?.invoke()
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

  fun load(slot: Int, quick: Boolean = false) = loadSlot(slot, quick, acceptOtherBuild = false)

  private fun loadSlot(slot: Int, quick: Boolean, acceptOtherBuild: Boolean, acceptedRam: Int? = null) {
    val file = store.state(slot)
    Thread {
      val header = XboxMemory.savedHeader(file)
      // Slots created before core_versions, or imported from another device, carry their own version.
      val stamp = activity.getSharedPreferences("core_versions", 0).getString(store.gameKey + "/" + slot, null)
      val warn = StateLoad.warn(header, stamp, file.lastModified(), BuildConfig.VERSION_NAME)
      if (warn && !acceptOtherBuild) {
        activity.runOnUiThread {
          showDialog(AlertDialog.Builder(activity).setMessage(R.string.state_other_build)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.state_load_anyway) { _, _ -> loadSlot(slot, quick, acceptOtherBuild = true) })
        }
        return@Thread
      }
      val current = activity.runningRamMb()
      val step = StateLoad.next(current, header?.ramMb, acceptedRam, quick) { memory ->
        activity.checkStateForLoad(file.absolutePath, memory)
      }
      activity.runOnUiThread {
        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
        when (step) {
          is StateLoad.Error -> showDialog(AlertDialog.Builder(activity)
            .setTitle(R.string.state_load_failed_title)
            .setMessage(step.reason)
            .setPositiveButton(android.R.string.ok, null))
          is StateLoad.ConfirmRam -> showDialog(AlertDialog.Builder(activity)
            .setTitle(R.string.state_memory_title)
            .setMessage(activity.getString(R.string.state_memory_message, step.memory, current))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(activity.getString(R.string.state_load_with_memory, step.memory)) { _, _ ->
              // The slot could have been replaced while the dialog was open.
              loadSlot(slot, quick, acceptOtherBuild, acceptedRam = step.memory)
            })
          is StateLoad.Ready -> loadChecked(slot, step.memory, step.quick)
        }
      }
    }.start()
  }

  private fun loadChecked(slot: Int, memory: Int, quick: Boolean) {
    if((quick || slot==SaveStateStore.QUICK_SLOT) && PlayOptions(activity).get("undo")==1) {
      val busy=showDialog(AlertDialog.Builder(activity).setCancelable(false).setMessage(R.string.undo_load))
      Thread {
        val err=runCatching { history.beforeLoad() }.getOrElse { it.message ?: activity.getString(R.string.state_save_failed_title) }
        activity.runOnUiThread {
          busy.dismiss()
          if(err==null) launchSlot(slot,memory) else Toast.makeText(activity,err,Toast.LENGTH_LONG).show()
        }
      }.start()
    } else launchSlot(slot,memory)
  }

  private fun launchSlot(slot:Int,memory:Int) {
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
          val busy=showDialog(AlertDialog.Builder(activity).setCancelable(false).setMessage(R.string.trash327))
          Thread {
            val deleted=runCatching {
              store.delete(slot) { history.archiveLocked(slot,"trash") }
            }
            activity.runOnUiThread {
              busy.dismiss()
              if(deleted.getOrDefault(false)) onDeleted() else Toast.makeText(activity,
                deleted.exceptionOrNull()?.message ?: activity.getString(R.string.ux_slot_blocked),Toast.LENGTH_LONG).show()
            }
          }.start()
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
