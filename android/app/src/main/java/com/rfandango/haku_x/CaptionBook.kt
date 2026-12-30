package com.rfandango.haku_x

import com.rfandango.haku_x.data.ExperienceSetting as S
import com.rfandango.haku_x.data.ExperienceOptions as Options

import com.rfandango.haku_x.data.TranslationProvider
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.*

internal data class PhraseList(val terms:Map<String,String>,val fixed:Map<String,String>) {
  companion object {
    fun parse(text:String):PhraseList {
      require(text.length<=65536)
      val words=linkedMapOf<String,String>()
      val exact=linkedMapOf<String,String>()
      for(row in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
        require('=' in row)
        val a=row.substringBefore('=').removePrefix("!").trim()
        val b=row.substringAfter('=').trim()
        require(a.length in 1..400 && b.length in 1..600 && words.size+exact.size<500)
        if(row.startsWith('!')) exact[a.lowercase()]=b else words[a]=b
      }
      return PhraseList(words,exact)
    }
  }
}

private class CaptionDb(context:Context):SQLiteOpenHelper(context,"game-captions.db",null,1) {
  override fun onCreate(db:SQLiteDatabase) {
    db.execSQL("CREATE TABLE phrases(scope TEXT NOT NULL,src TEXT NOT NULL,dst TEXT NOT NULL,UNIQUE(scope,src))")
    db.execSQL("CREATE TABLE glossary(scope TEXT PRIMARY KEY,body TEXT NOT NULL)")
  }
  override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int) = Unit
}

internal class CaptionBook(context:Context,game:String,val source:String,val target:String="ru",provider:TranslationProvider=TranslationProvider.OPUS) {
  val gameId=game
  private val scope="$game/$source-$target"
  private val cacheScope=provider.cacheScope(scope)
  private val builtins=if(source=="en" && target=="ru") CaptionCleanup.glossary(game) else emptyMap()
  private val db get()=checkNotNull(database).writableDatabase
  init {
    synchronized(CaptionBook::class.java) {
      if(database==null) database=CaptionDb(context.applicationContext)
    }
  }
  fun dictionary()=db.rawQuery("SELECT body FROM glossary WHERE scope=?",arrayOf(scope)).use {
    if(it.moveToFirst()) it.getString(0) else ""
  }
  fun entries(count:Int=500)=db.rawQuery("SELECT src,dst FROM phrases WHERE scope=? ORDER BY rowid DESC LIMIT ?",arrayOf(cacheScope,count.toString())).use {
    val result=linkedMapOf<String,String>()
    while(it.moveToNext()) result[it.getString(0)]=it.getString(1)
    result
  }
  fun save(body:String) {
    PhraseList.parse(body)
    db.beginTransaction()
    try {
      db.execSQL("INSERT OR REPLACE INTO glossary VALUES(?,?)",arrayOf(scope,body))
      // A glossary edit affects both providers, while manual cache clearing is local.
      db.delete("phrases","scope IN (?,?)",arrayOf(
        TranslationProvider.OPUS.cacheScope(scope), TranslationProvider.GOOGLE.cacheScope(scope)))
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }
  fun clear() { db.delete("phrases","scope=?",arrayOf(cacheScope)) }
  fun snapshot(reuse:Boolean):CaptionMemory {
    val rules=PhraseList.parse(dictionary())
    val custom=rules.terms.keys.map { it.lowercase() }.toSet()
    return CaptionMemory(builtins.filterKeys { it.lowercase() !in custom }+rules.terms,
      rules.fixed,if(reuse) entries() else emptyMap())
  }
  fun remember(src:String,dst:String) {
    if(src.length>400 || dst.length>600) return
    db.beginTransaction()
    try {
      db.execSQL("INSERT OR REPLACE INTO phrases VALUES(?,?,?)",arrayOf(cacheScope,src,dst))
      db.execSQL("DELETE FROM phrases WHERE scope=? AND rowid NOT IN (SELECT rowid FROM phrases WHERE scope=? ORDER BY rowid DESC LIMIT 500)",arrayOf(cacheScope,cacheScope))
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }
  private companion object { @Volatile var database:CaptionDb?=null }
}

internal data class CaptionMemory(val terms:Map<String,String>,val fixed:Map<String,String>,val recent:Map<String,String>) {
  fun lookup(text:String)=fixed[text.replace('\n',' ').lowercase()] ?: terms.entries.firstOrNull { it.key.equals(text,true) }?.value ?: recent[text]
}

// Engines receive text only. Network use requires a separate, explicit opt-in.
internal fun interface CaptionEngine { suspend fun translate(text:String):String? }

internal class GameTranslator(private val book:CaptionBook,private val reuse:Boolean,private val engine:CaptionEngine?):CaptionEngine {
  private var loaded:CaptionMemory?=null
  override suspend fun translate(text:String):String?=translateLive(text,null)

  suspend fun translateLive(text:String,partial:((String)->Unit)?):String? {
    val memory=loaded ?: withContext(Dispatchers.IO) {
      runCatching { book.snapshot(reuse || engine==null) }.getOrElse { CaptionMemory(emptyMap(),emptyMap(),emptyMap()) }
    }.also { loaded=it }
    memory.lookup(text)?.let { return it }
    if(engine==null) return null
    val prepared=withContext(Dispatchers.Default) {
      val clean=if(book.source=="en") CaptionCleanup.english(text) else text
      // Keep native English names on the input side of the bilingual network.
      // User-defined glossary substitutions still take precedence.
      val names=if(book.source=="en" && book.target=="ru") CaptionCleanup.glossary(book.gameId) else emptyMap()
      CaptionCleanup.prepare(clean,memory.terms.filter { (k,v) -> names[k]!=v })
    }
    val translated=(if(engine is OpusTranslator && partial!=null)
      engine.translateParts(prepared,partial) else engine.translate(prepared)) ?: return null
    if(reuse && translated.isNotBlank()) withContext(Dispatchers.IO) { runCatching { book.remember(text,translated) }; Unit }
    return translated
  }
}
