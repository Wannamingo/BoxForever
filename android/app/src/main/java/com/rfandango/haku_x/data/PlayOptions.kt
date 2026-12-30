package com.rfandango.haku_x.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Writes originate in the launcher. Each edit merges into the last committed document. */
internal class PlayOptions(ctx: Context) {
  private val file=AtomicFile(File(ctx.filesDir,"game-comfort.json"))
  private fun read()=try { JSONObject(file.readFully().decodeToString()) }
    catch(_:java.io.FileNotFoundException) { JSONObject() }
  private var json=synchronized(lock) { runCatching { read() }.getOrElse { JSONObject() } }
  fun get(key:String,default:Int=0)=json.optInt(key,default)
  fun put(key:String,value:Int):Boolean = synchronized(lock) {
    runCatching {
      val next=read().put(key,value)
      val out=file.startWrite()
      try { out.write(next.toString().toByteArray()); file.finishWrite(out) }
      catch(t:Throwable) { file.failWrite(out); throw t }
      json=next
    }.isSuccess
  }
  companion object { private val lock=Any() }
}
