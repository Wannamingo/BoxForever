package com.rfandango.haku_x

import ai.onnxruntime.*
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer

/** Single caller. Retain the first decoder result for cross-attention and
 * the latest result for self-attention, closing the rest immediately. */
internal class MarianSession(directory:File,private val lex:OpusLexicon,compact:File?=null):Closeable {
  private val env=OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
  // The merged decoder always emits a single distribution for one token.
  // Reuse storage instead of copying a 60k-float buffer for every token.
  private val scores=FloatArray(lex.start.toInt()+1)
  private val logits=ByteBuffer.allocateDirect(scores.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()
  private val encoder:OrtSession
  private val decoder:OrtSession
  var compactActive=false
    private set
  init {
    OrtSession.SessionOptions().use { options ->
      // Let ORT balance remaining work across available cores without pinning FEX.
      options.setIntraOpNumThreads(if(Runtime.getRuntime().availableProcessors()<=4) 1 else 2)
      options.addConfigEntry("session.dynamic_block_base","4")
      options.setInterOpNumThreads(1)
      options.setMemoryPatternOptimization(false)
      options.setCPUArenaAllocator(false)
      options.addConfigEntry("session.intra_op.allow_spinning","0")
      encoder=env.createSession(File(directory,"encoder_model_quantized.onnx").absolutePath,options)
      try {
        val normal=File(directory,"decoder_model_merged_quantized.onnx")
        decoder=if(compact==null) env.createSession(normal.absolutePath,options) else try {
          env.createSession(compact.absolutePath,options).also { compactActive=true }
        } catch(e:OrtException) {
          env.createSession(normal.absolutePath,options)
        }
      } catch(t:Throwable) { encoder.close(); throw t }
    }
  }
  override fun close() { try { decoder.close() } finally { encoder.close() } }
  private fun ids(a:LongArray)=OnnxTensor.createTensor(env,LongBuffer.wrap(a),longArrayOf(1,a.size.toLong()))
  fun run(text:String,target:String?,checkActive:()->Unit):String {
    val input=lex.encode(text,target)
    require(input.size in 1..512)
    ids(input).use { tokens ->
      ids(LongArray(input.size){1L}).use { mask ->
        encoder.run(mapOf("input_ids" to tokens,"attention_mask" to mask)).use { hidden ->
          val args=hashMapOf("encoder_hidden_states" to hidden[0] as OnnxTensor,"encoder_attention_mask" to mask)
          val blank=ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { limit(0) }
          OnnxTensor.createTensor(env,blank,longArrayOf(1,8,0,64)).use { empty ->
            OnnxTensor.createTensor(env,booleanArrayOf(false)).use { start ->
              OnnxTensor.createTensor(env,booleanArrayOf(true)).use { next ->
                OnnxTensor.createTensor(env,logits,longArrayOf(1,1,scores.size.toLong())).use { pinned ->
                  return decode(args,empty,start,next,pinned,minOf(96,input.size*3+12),checkActive)
                }
              }
            }
          }
        }
      }
    }
  }
  private fun decode(args:MutableMap<String,OnnxTensor>,empty:OnnxTensor,start:OnnxTensor,
    next:OnnxTensor,pinned:OnnxTensor,limit:Int,checkActive:()->Unit):String {
    var first:OrtSession.Result?=null
    var prev:OrtSession.Result?=null
    val output=ArrayList<Int>()
    var word=lex.start
    try {
      val past=decoder.inputNames.filter { it.startsWith("past_key_values.") }
        .associateWith { it.replaceFirst("past_key_values.","present.") }
      val fixed=mapOf("logits" to pinned)
      val firstOutputs=past.values.toSet()
      val laterOutputs=firstOutputs.filterNot { it.contains(".encoder.") }.toSet()
      for(step in 0 until limit) {
        checkActive()
        args["use_cache_branch"]=if(step==0) start else next
        for((input,name) in past) {
          val owner=if(name.contains(".encoder.")) first else prev
          args[input]=if(owner==null) empty else owner.get(name).get() as OnnxTensor
        }
        val result=ids(longArrayOf(word)).use { token ->
          args["input_ids"]=token
          decoder.run(args,if(step==0) firstOutputs else laterOutputs,fixed)
        }
        if(first==null) first=result
        if(prev!==first) prev?.close()
        prev=result
        logits.rewind()
        logits.get(scores)
        logits.rewind()
        var best=Float.NEGATIVE_INFINITY
        var idx=0
        for(i in 0 until lex.start.toInt()) {
          val score=scores[i]
          if(score>best) { best=score; idx=i }
        }
        if(idx==0) break
        output.add(idx)
        word=idx.toLong()
        if(output.size>=5 && output.takeLast(5).all { it==idx }) break
      }
      return lex.decode(output)
    } finally {
      if(prev!==first) prev?.close()
      first?.close()
    }
  }
}
