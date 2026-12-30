package com.rfandango.haku_x

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*
import org.json.JSONArray
import java.util.concurrent.Executors

internal object SpeechBridge {
  @JvmStatic external fun open(model:String,vad:String):Boolean
  @JvmStatic external fun reset(terms:String?):Boolean
  @JvmStatic external fun poll():ByteArray?
  @JvmStatic external fun close()
}

internal class SpeechLines {
  private var last=""
  private var lastTime=-900L
  private var prior=emptyList<String>()
  private var priorTime=-2000L

  // tinyasr revises the tail repeatedly, sometimes reversing a verb or adding
  // a negation. Require a second hypothesis and a sentence boundary, or a
  // sufficiently long stable prefix. A commit can always correct the result.
  private fun stable(words:List<String>,time:Long):String {
    val old=prior
    val fresh=time-priorTime in 0..1800
    prior=words
    priorTime=time
    if(!fresh) return ""
    var agreed=0
    while(agreed<minOf(old.size,words.size) && old[agreed]==words[agreed]) agreed++
    val end=(agreed-1 downTo 0).firstOrNull {
      val word=words[it].trimEnd('"','”')
      word.lastOrNull() in listOf('.','!','?') && !word.endsWith("...") &&
        word.lowercase() !in listOf("mr.","mrs.","dr.","ms.")
    }
    val count=when {
      end!=null -> end+1
      agreed>=8 -> agreed-2
      else -> return ""
    }
    var limit=count
    if(end==null) {
      while(limit>0 && words[limit-1].trim().lowercase() in dangling) limit--
      if(limit<4) return ""
    }
    return words.take(limit).joinToString("").trim()
  }

  private companion object {
    val dangling=setOf("a","an","the","for","of","by","and","to","in","on","can","can't","could","not","don't","will","won't","with","that","but","or","we","it","he","she","i","you","they")
  }

  fun take(events:JSONArray,time:Long):String? {
    var output:String?=null
    for(i in 0 until events.length()) {
      val e=events.getJSONObject(i)
      val final=e.optString("type")=="commit"
      if(!final && e.optString("type")!="partial") continue
      val parts=buildList<String> {
        for(key in if(final) listOf("words") else listOf("open","tail")) {
          val words=e.optJSONArray(key) ?: continue
          for(j in 0 until words.length()) {
            val word=words.getJSONObject(j)
            val prefix=if(isNotEmpty() && !word.optBoolean("join")) " " else ""
            add(prefix+word.getString("text"))
          }
        }
      }
      val line=if(final) {
        prior=emptyList()
        parts.joinToString("").trim()
      } else stable(parts,time)
      if(line.length<2 || (line==last && time-lastTime<3500L) || line.none { it.isLetter() }) continue
      if(!final && (time-lastTime<700L || output!=null)) continue
      last=line
      lastTime=time
      output=line.takeLast(240)
    }
    return output
  }
}

/** No microphone, network or audio callback. One serial worker owns all native state. */
internal class SpeechPipe(context:Context,private val game:String,
  private val deliver:(String)->Unit,private val failure:()->Unit) {
  private val app=context.applicationContext
  @Volatile private var enabled=false
  @Volatile private var epoch=0L
  private val job=CoroutineScope(dispatcher).launch {
    owner.lock()
    try {
      check(SpeechFiles.valid(app))
      val paths=SpeechFiles.files(app)
      val hints=CaptionBook(app,game,"en").snapshot(false).terms.keys
        .filter { it.all { c -> c.code in 32..126 } }.joinToString(", ").take(512)
      check(SpeechBridge.open(paths[0].absolutePath,paths[1].absolutePath))
      if(BuildConfig.DEBUG) Log.i("BFSpeech","ready tinyasr v10")
      var generation=-1L
      var lines=SpeechLines()
      var retries=0
      while(isActive) {
        if(!enabled) {
          if(generation>=0) SpeechBridge.reset(null)
          generation=-1
          delay(60)
          continue
        }
        val ticket=epoch
        if(generation!=ticket) {
          check(SpeechBridge.reset(hints))
          lines=SpeechLines()
          generation=ticket
        }
        val bytes=SpeechBridge.poll()
        if(bytes==null) { delay(18); continue }
        if(bytes.isEmpty()) {
          generation=-1
          Log.w("BFSpeech","backlog or inference reset")
          check(++retries<=4)
          continue
        }
        retries=0
        if(bytes.size<=2) continue
        val time=SystemClock.uptimeMillis()
        val line=lines.take(JSONArray(bytes.toString(Charsets.UTF_8)),time) ?: continue
        withContext(Dispatchers.Main) {
          if(enabled && epoch==ticket && SystemClock.uptimeMillis()-time<800) {
            if(BuildConfig.DEBUG) Log.d("BFSpeech","speech words=${line.count { it==' ' }+1}")
            deliver(line)
          }
        }
      }
    } catch(e:CancellationException) { throw e }
    catch(t:Throwable) {
      Log.w("BFSpeech","unavailable ${t.javaClass.simpleName}")
      withContext(Dispatchers.Main) { failure() }
    } finally { runCatching { SpeechBridge.close() }; owner.unlock() }
  }
  fun play(on:Boolean) {
    if(enabled!=on) { epoch++; enabled=on }
  }
  fun close() { play(false); job.cancel() }
  private companion object {
    val owner=kotlinx.coroutines.sync.Mutex()
    val dispatcher=Executors.newSingleThreadExecutor { task ->
      Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); task.run() },"BF-game-ASR")
    }.asCoroutineDispatcher()
  }
}
