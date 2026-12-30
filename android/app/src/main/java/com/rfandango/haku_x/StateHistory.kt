package com.rfandango.haku_x

import android.app.AlertDialog
import android.widget.Toast
import com.rfandango.haku_x.data.*
import java.io.File
import java.text.DateFormat

internal class StateHistory(private val host: NativeCoreActivity, private val store: SaveStateStore,
    private val dialog: (AlertDialog.Builder)->AlertDialog) {
  private val root=File(host.filesDir,"recovery/"+store.dir.name)
  private val undo=File(root,"undo/checkpoint.hxs")
  private fun copies(kind:String)=root.listFiles().orEmpty().filter {
    it.isFile && it.name.startsWith("$kind-") && it.extension=="zip"
  }.sortedByDescending { it.lastModified() }
  fun archiveLocked(slot:Int,kind:String) {
    if(!store.state(slot).isFile) return
    check(SlotArchive.gameKey.matches(store.gameKey)) { host.getString(R.string.unknown327) }
    StorageBudget.checkSpace(host,store.state(slot).length())
    root.mkdirs()
    val tmp=File.createTempFile("writing",".tmp",root)
    try {
      val version = SlotArchive.writeLocked(store,slot,tmp).version
      // Retrying a failed save must not evict another generation of history.
      val suffix = if (kind == "quick") version.sha + "-" + version.time else System.currentTimeMillis().toString()
      val file = File(root, "$kind-$slot-$suffix.zip")
      check(tmp.renameTo(file))
      copies(kind).drop(if(kind=="trash") 10 else 3).forEach { it.delete() }
    } finally { tmp.delete() }
  }
  fun beforeLoad(): String? {
    if(PlayOptions(host).get("undo")!=1) return null
    StorageBudget.checkSpace(host,host.runningRamMb()*StorageBudget.MB)
    undo.parentFile!!.mkdirs()
    return StateLoad.replaceUndo(undo, host::saveCoreState, host::checkCoreState)
  }
  fun show(load:(Int)->Unit) {
    val files=listOfNotNull(undo.takeIf { it.isFile }) + copies("quick") + copies("trash")
    if(files.isEmpty()) { Toast.makeText(host,R.string.state_none,Toast.LENGTH_SHORT).show(); return }
    val labels=files.map {
      val name=when { it==undo->R.string.undo327;it.name.startsWith("trash")->R.string.trash327;else->R.string.history327 }
      host.getString(name)+" · "+DateFormat.getDateTimeInstance().format(java.util.Date(it.lastModified()))
    }
    dialog(AlertDialog.Builder(host).setTitle(R.string.recovery327).setItems(labels.toTypedArray()) { _,i ->
      val file=files[i]
      val busy=dialog(AlertDialog.Builder(host).setCancelable(false).setMessage(R.string.recovery327))
      Thread {
        val result=runCatching {
          if(file==undo) {
            val ram=XboxMemory.savedRamMb(file) ?: host.runningRamMb()
            host.checkStateForLoad(file.absolutePath, ram)?.let { error(it) }
            host.runOnUiThread { busy.dismiss(); host.restartInto(file.absolutePath,ram) }
          } else {
            StorageBudget.checkSpace(host,file.length()*2)
            val slot=SlotArchive.restore(host,store,file) {
              (1..SaveStateStore.SLOTS).firstOrNull { !store.occupied(it) }
            } ?: error(host.getString(R.string.no_free327))
            host.runOnUiThread { busy.dismiss(); load(slot) }
          }
        }
        result.onFailure { error -> host.runOnUiThread {
          busy.dismiss()
          Toast.makeText(host,error.message,Toast.LENGTH_LONG).show()
        } }
      }.start()
    })
  }
}
