package com.rfandango.haku_x

import com.rfandango.haku_x.data.ExperienceSetting as S
import com.rfandango.haku_x.data.ExperienceOptions as Options

internal data class Crop(val x:Int,val y:Int,val right:Int,val bottom:Int) {
  fun pixels(w:Int,h:Int) = Crop(x*w/100,y*h/100,right*w/100,bottom*h/100)
  companion object {
    fun custom(o:Options): Crop {
      val l=o[S.TEXT_X].coerceAtMost(85)
      val t=o[S.TEXT_Y].coerceAtMost(90)
      return Crop(l,t,o[S.TEXT_R].coerceAtLeast(l+15),o[S.TEXT_B].coerceAtLeast(t+10))
    }
  }
}

internal class ScanPlan(private val area:Int,private val custom:Crop) {
  var zone = if (area==3) 0 else area
    private set
  private var misses = 0
  private var repeats = 0
  private var last = ""
  fun reset() { misses=0; repeats=0; last=""; if(area==3) zone=0 }
  fun rect(w:Int,h:Int):Crop {
    if (zone==4) return custom.pixels(w,h)
    val band=CaptionBand.forRegion(h,zone)
    return Crop(0,band.top,w,band.bottom)
  }
  fun observe(text:String) {
    repeats=if(text==last) repeats+1 else 0
    last=text
    if(text.isNotEmpty()) misses=0
    else if(area==3 && ++misses>=2) {
      zone=(zone+1)%3
      misses=0
    }
  }
  fun period(fixed:Long,adaptive:Boolean,cost:Long,uncertain:Boolean):Long = when {
    !adaptive -> fixed
    cost >= 360 -> 1200
    uncertain -> 220
    last.isEmpty() -> if(area==3 || repeats==0) 320 else 850
    repeats==0 -> 300
    repeats==1 -> 500
    else -> 750
  }
}

/** Ignore one-frame spelling changes without holding back a different line. */
internal class CaptionVote {
  private val recent = ArrayDeque<String>()
  private var stable = ""
  fun reset() { recent.clear(); stable="" }
  fun choose(value:String):String {
    if(value.isEmpty()) return ""
    if(stable.isEmpty() || !similar(stable,value)) {
      reset()
      stable=value
    }
    recent.addLast(value)
    if(recent.size>3) recent.removeFirst()
    if(value!=stable && recent.count { it==value }>=2) stable=value
    return stable
  }
  companion object {
    fun similar(a:String,b:String,limit:Int=maxOf(a.length,b.length)/8):Boolean {
      if(a==b) return true
      if(limit==0 || kotlin.math.abs(a.length-b.length)>limit) return false
      val row=IntArray(b.length+1){it}
      for(i in a.indices) {
        var diag=row[0]
        row[0]=i+1
        var best=row[0]
        for(j in b.indices) {
          val above=row[j+1]
          row[j+1]=minOf(above+1,row[j]+1,diag+if(a[i].equals(b[j],true))0 else 1)
          diag=above
          best=minOf(best,row[j+1])
        }
        if(best>limit) return false
      }
      return row.last()<=limit
    }
  }
}

internal object CaptionCleanup {
  private val noise=Regex("""[|~^\uFFFD]+""")
  private val inner=Regex("(?<=[a-zA-Z])[01I](?=[a-z])")
  private val spaces=Regex("\\s+")
  private val beforeMark=Regex(" +([,.!?])")
  private val hyphen=Regex("(?<=[a-z])- +(?=[a-z])")
  private val dialogue=Regex("(?<=[.!?])\\s+[-–—]\\s+")
  fun normalize(raw:String):String {
    val joined=raw.replace('’','\'').replace('“','"').replace('”','"')
      .replace(noise," ").replace(spaces," ").trim().replace(hyphen,"")
      .replace(beforeMark,"$1").replace(dialogue,"\n")
    return inner.replace(joined) { if(it.value=="0") "o" else "l" }
  }
  // Dialogue in all capitals often gets interpreted as a series of acronyms.
  // Preserve short UI labels and numbers.
  private val upperLine=Regex("""(?m)^.*$""")
  private val startOfSentence=Regex("""(^|[.!?]\s+)([-–—" ]*)([a-z])""")
  private val pronoun=Regex("""\bi\b""")
  private val markSpace=Regex("""([?!,])(?=[a-zA-Z])""")
  private val contractions=Regex("""(?i)\b(i|you|we|they|he|she|it|that|there|let|what|who|how)\s*'\s*(s|m|re|ve|d|ll)\b""")
  fun english(value:String):String {
    val joined=value.replace(markSpace,"$1 ").replace(contractions,"$1'$2")
    return upperLine.replace(joined) { m ->
      val line=m.value
      if(line.any { it in 'a'..'z' } || line.count { it in 'A'..'Z' }<12 || line.count { it==' ' }<3) line
      else startOfSentence.replace(line.lowercase().replace(pronoun,"I")) {
        it.groupValues[1]+it.groupValues[2]+it.groupValues[3].uppercase()
      }
    }
  }

  fun glossary(game:String):Map<String,String> = if(game.substringBefore('.').equals("5553004C",true))
    mapOf("Jack Driscoll" to "Джек Дрисколл","Ann Darrow" to "Энн Дэрроу",
      "Carl Denham" to "Карл Дэнхем","Skull Island" to "Остров Черепа",
      "Venture" to "«Венчур»","Preston" to "Престон","Denham" to "Дэнхем",
      "Darrow" to "Дэрроу","Carl" to "Карл","Jack" to "Джек","Ann" to "Энн")
    else emptyMap()

  fun prepare(text:String, terms:Map<String,String>):String {
    if(terms.isEmpty()) return text
    val matcher = Regex("(?<![\\p{L}\\p{N}])(?:"+
      terms.keys.sortedByDescending { it.length }.joinToString("|"){Regex.escape(it)}+
      ")(?![\\p{L}\\p{N}])",RegexOption.IGNORE_CASE)
    return matcher.replace(text) { match -> terms.entries.first { it.key.equals(match.value,true) }.value }
  }
}
