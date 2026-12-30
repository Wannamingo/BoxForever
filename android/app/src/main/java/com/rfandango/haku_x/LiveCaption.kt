package com.rfandango.haku_x

/** Local to one translator, hence one language pair and game session.
 * Fix harmless spacing and punctuation variants, never drop words or numbers. */
internal class SentenceReuse(private val capacity:Int=96) {
  private val values=object:LinkedHashMap<String,String>(capacity,0.75f,true) {
    override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,String>?)=size>capacity
  }
  private val spaces=Regex("\\s+")
  private val beforeMark=Regex(" +([,.;!?])")
  private fun key(text:String)=text.trim().replace('’','\'').replace('‘','\'')
    .replace("…","...").replace(spaces," ").replace(beforeMark,"$1")
  operator fun get(text:String)=values[key(text)]
  fun put(text:String,result:String) {
    if(text.length<=240 && result.isNotBlank() && result.length<=600) values[key(text)]=result
  }
}

/** Hysteresis avoids bouncing between priorities on short clock dips. */
internal class CaptionLoad {
  var busy=false
    private set
  private var slow=0
  private var good=0
  fun update(percent:Float?):Boolean {
    if(percent==null || !percent.isFinite()) return busy
    slow=if(percent<93) slow+1 else 0
    good=if(percent>=98) good+1 else 0
    if(slow>=2) busy=true
    if(good>=3) busy=false
    return busy
  }
}

internal object CaptionTiming {
  // A new translation always supersedes the last. Never queue old captions.
  fun remaining(chars:Int,elapsed:Long):Long =
    ((650L+chars*32L).coerceIn(1000L,3000L)-elapsed.coerceAtLeast(0)).coerceAtLeast(0)
}
