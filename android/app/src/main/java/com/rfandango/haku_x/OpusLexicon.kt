package com.rfandango.haku_x

import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer

internal data class OpusPack(val id:String,val repo:String,val revision:String,
  val encoderBytes:Long,val encoderHash:String,val decoderBytes:Long,val decoderHash:String) {
  val bytes get()=encoderBytes+decoderBytes
  val uri get()="https://huggingface.co/$repo/resolve/$revision/onnx/"
}

internal object OpusRoutes {
  val targets=listOf("ru","en","es","de","pt","fr","it")
  private val romance=setOf("es","pt","fr","it")
  fun route(from:String,to:String):List<OpusPack> {
    require(to in targets)
    if(from==to) return emptyList()
    opusCatalog["$from-$to"]?.let { return listOf(it) }
    return buildList {
      if(from!="en") add(opusCatalog.getValue(if(from in romance) "ROMANCE-en" else "$from-en"))
      if(to!="en") add(opusCatalog.getValue(if(to in romance) "en-ROMANCE" else "en-$to"))
    }
  }
  fun estimate(size:Long)=(size+1048575)/1048576
}

/** Unigram Viterbi segmentation, with a compiled table of vocabulary scores.
 * NFKC and whitespace folding approximate SentencePiece nmt_nfkc. */
internal class OpusLexicon(stream:InputStream) {
  private val index=HashMap<String,Int>(48000)
  private val pieces:Array<String>
  private val scores:FloatArray
  private var maxWord=1
  val start:Long get()=pieces.lastIndex.toLong()
  init {
    DataInputStream(stream.buffered(65536)).use { data ->
      val n=data.readInt()
      require(n in 1..100000)
      scores=FloatArray(n)
      val bytes=ByteArray(65536)
      pieces=Array(n) { i ->
        val length=data.readUnsignedShort()
        scores[i]=data.readFloat()
        data.readFully(bytes,0,length)
        val piece=String(bytes,0,length,Charsets.UTF_8)
        if(scores[i].isFinite() || piece.startsWith(">>")) {
          index[piece]=i
          maxWord=maxOf(maxWord,length.coerceAtMost(128))
        }
        piece
      }
    }
  }

  fun encode(input:String,target:String?=null):LongArray {
    val text="▁"+Normalizer.normalize(input.replace('’','\'').replace('‘','\''),Normalizer.Form.NFKC).trim().replace(Regex("\\s+"),"▁")
    val cost=FloatArray(text.length+1){Float.NEGATIVE_INFINITY}
    val previous=IntArray(cost.size)
    val ids=IntArray(cost.size)
    cost[0]=0f
    for(i in text.indices) {
      if(!cost[i].isFinite()) continue
      val one=i+Character.charCount(text.codePointAt(i))
      fun extend(end:Int,id:Int,score:Float) {
        val candidate=cost[i]+score
        if(candidate>cost[end]) {
          previous[end]=i
          ids[end]=id
          cost[end]=candidate
        }
      }
      var single=false
      for(end in one..minOf(text.length,i+maxWord)) {
        val id=index[text.substring(i,end)] ?: continue
        if(!scores[id].isFinite()) continue
        extend(end,id,scores[id])
        if(end==one) single=true
      }
      if(!single) extend(one,1,-100f)
    }
    val result=ArrayList<Long>()
    result.add(0L)
    var end=text.length
    while(end>0) {
      val id=ids[end].toLong()
      if(id!=1L || result.last()!=1L) result.add(id)
      end=previous[end]
    }
    if(target!=null) result.add(index.getValue(">>$target<<").toLong())
    result.reverse()
    return result.toLongArray()
  }
  fun decode(ids:List<Int>)=buildString {
    for(i in ids) if(i!=1 && !pieces[i].startsWith(">>")) append(pieces[i])
  }.replace('▁',' ').trim()
}

internal object OpusSentences {
  private val split=Regex("""(?<!Mr\.)(?<!Dr\.)(?<!Mrs\.)(?<!Ms\.)(?<=[.?!。！？])\s+|[\r\n]+""")
  fun parts(text:String)=split.split(text).flatMap { sentence ->
    val result=mutableListOf<String>()
    var tail=sentence.trim().trimStart('–','—','-').trim()
    while(tail.length>240) {
      val cut=tail.lastIndexOf(' ',240).takeIf { it>80 } ?: if(tail[239].isHighSurrogate()) 239 else 240
      result.add(tail.take(cut))
      tail=tail.drop(cut).trimStart()
    }
    if(tail.isNotEmpty()) result.add(tail)
    result
  }
}
