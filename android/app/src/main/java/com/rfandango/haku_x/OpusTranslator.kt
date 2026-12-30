package com.rfandango.haku_x

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.*

/** Only this serial worker touches the sessions. Manual translation and
 * subtitles can share the same model while the game is paused. */
internal class OpusTranslator(context:Context,from:String,private val to:String):TranslationClient {
  private val app=context.applicationContext
  private val route=OpusRoutes.route(from,to)
  private val sentences=SentenceReuse()
  @Volatile var underLoad=false
  private val held=linkedMapOf<OpusPack,MarianSession>()
  @Volatile private var closed=false

  private fun load(p:OpusPack):MarianSession {
    check(!closed)
    return held.getOrPut(p) {
      val existing=active[p]
      if(existing!=null) {
        existing.users++
        existing.session
      } else {
        val begin=SystemClock.elapsedRealtime()
        val lex=OpusLexicon(app.assets.open("opus/${p.id}.lex"))
        val dir=p.directory(app)
        val compact=runCatching { CompactDecoder.prepare(dir,app.assets.open("opus/${p.id}.int8")) }
          .onFailure { Log.w("BFOpus","compact fallback: ${it.javaClass.simpleName}") }.getOrNull()
        val session=MarianSession(dir,lex,compact)
        if(BuildConfig.DEBUG) Log.i("BFOpus","compact=${session.compactActive} bytes=${compact?.length()}")
        active[p]=Loaded(session,1)
        if(BuildConfig.DEBUG) Log.i("BFOpus","loaded ${p.id} ms=${SystemClock.elapsedRealtime()-begin}")
        session
      }
    }
  }

  init {
    // Preload before the first OCR request without ever waiting on the UI.
    worker.launch {
      runCatching { route.forEach(::load) }.onFailure {
        if(!closed) Log.w("BFOpus","load failed: ${it.javaClass.simpleName}")
      }
    }
  }
  override suspend fun translate(text:String):String=translateParts(text,null)

  suspend fun translateParts(text:String,partial:((String)->Unit)?):String=withContext(dispatcher) {
    if(route.isEmpty()) return@withContext text
    val job=coroutineContext.job
    val started=SystemClock.elapsedRealtime()
    val results=mutableListOf<String>()
    val separator=if(text.contains('\n')) "\n" else " "
    val parts=OpusSentences.parts(text)
    var hits=0
    val reduced=partial!=null && underLoad
    // Keep the game threads ahead of heavy translation on a slow device.
    if(reduced) runCatching { Process.setThreadPriority(4) }
    try {
      for((index,part) in parts.withIndex()) {
        job.ensureActive()
        val cached=sentences[part]
        var line=cached ?: part
        if(cached!=null) hits++ else for(pack in route) {
          job.ensureActive()
          val session=load(pack)
          line=session.run(line,if(pack.id=="en-ROMANCE") to else null) {
            job.ensureActive()
            check(!closed)
            if(reduced) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L)
          }
          if(line.isBlank()) break
        }
        if(line.isNotBlank()) {
          if(cached==null) sentences.put(part,line)
          results.add(line)
          if(partial!=null && index<parts.lastIndex && (cached==null || sentences[parts[index+1]]==null)) {
            val prefix=results.joinToString(separator)
            withContext(Dispatchers.Main.immediate) { partial(prefix) }
          }
        }
      }
    } catch(e:CancellationException) { throw e }
    catch(t:Throwable) {
      Log.e("BFOpus","translation failed: ${t.javaClass.simpleName}")
      throw t
    } finally {
      if(reduced) runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
    }
    if(BuildConfig.DEBUG) Log.d("BFOpus","inferenceMs=${SystemClock.elapsedRealtime()-started} sentences=${results.size} hits=$hits reduced=$reduced")
    results.joinToString(separator)
  }
  override fun close() {
    closed=true
    worker.launch {
      for(p in held.keys) {
        val ref=active.getValue(p)
        if(--ref.users==0) {
          active.remove(p)
          runCatching { ref.session.close() }
        }
      }
      held.clear()
    }
  }
  private class Loaded(val session:MarianSession,var users:Int)
  private companion object {
    val dispatcher=Executors.newSingleThreadExecutor { fn ->
      Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);fn.run() },"BF-OPUS")
    }.asCoroutineDispatcher()
    val worker=CoroutineScope(SupervisorJob()+dispatcher)
    val active=mutableMapOf<OpusPack,Loaded>()
  }
}
