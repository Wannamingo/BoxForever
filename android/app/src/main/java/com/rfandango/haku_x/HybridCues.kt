package com.rfandango.haku_x

/** Compare entire cues. Never splice in a word from another scene. All times
 * are monotonic milliseconds. Called only on the main thread. */
internal class HybridCues {
  private var screen=""
  private var seen=-5000L
  private var weak=false
  private var voice=""
  private var heard=-5000L
  private var firstScan=-1L
  private var blanks=0

  fun reset() {
    screen=""
    voice=""
    seen=-5000
    heard=-5000
    firstScan=-1
    blanks=0
    weak=false
  }

  fun speech(line:String,now:Long):String? {
    if(line.isBlank()) return null
    heard=now
    voice=line
    if(screen.isNotEmpty() && now-seen in 0..1100) {
      return if(weak && agrees(screen,line)) line else null
    }
    return if(firstScan>=0 && blanks>=2 && now-seen>1100 && now-firstScan>=600) line else null
  }

  fun visual(line:String,low:Boolean,now:Long):String {
    if(firstScan<0) firstScan=now
    if(line.isNotEmpty()) {
      screen=line
      seen=now
      blanks=0
      weak=low
      return if(low && now-heard in 0..1100 && agrees(line,voice)) voice else line
    }
    blanks++
    if(blanks>=2 && now-seen>1100 && now-firstScan>=600) {
      screen=""
      if(heard>seen && now-heard in 0..1400) return voice
    }
    return ""
  }

  private fun agrees(a:String,b:String):Boolean {
    val x=word.findAll(a.lowercase()).map { it.value }.toList()
    val y=word.findAll(b.lowercase()).map { it.value }.toList()
    if(x.size<4 || x.size!=y.size) return false
    val diff=x.indices.filter { x[it]!=y[it] }
    if(diff.size!=1) return false
    val i=diff.single()
    if(minOf(x[i].length,y[i].length)<4 || x[i] in fixedWords || y[i] in fixedWords) return false
    if(x[i].any(Char::isDigit) || y[i].any(Char::isDigit)) return false
    // Close spelling and matching neighbours, not merely a common topic.
    return CaptionVote.similar(x.joinToString(" "),y.joinToString(" ")) &&
      CaptionVote.similar(x[i],y[i],1)
  }

  private companion object {
    val word=Regex("[a-z0-9']+")
    val fixedWords=setOf("never","don't","can't","won't","isn't","wouldn't","shouldn't","didn't","doesn't","couldn't","mustn't","cannot","without","left","right","north","south","east","west")
  }
}
