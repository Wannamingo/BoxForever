package com.rfandango.haku_x

import java.io.*
import java.security.MessageDigest

/** The APK pins the output digest. Stream from a verified pack instead of
 * holding both the full and the compact decoder in the Android heap. */
internal object CompactDecoder {
  const val original="decoder_model_merged_quantized.onnx"

  @Synchronized fun prepare(dir:File,recipe:InputStream):File =
    DataInputStream(recipe.buffered()).use { data ->
      val expected=ByteArray(32).also { data.readFully(it) }
      val size=data.readInt()
      val count=data.readInt()
      require(size in 1..100_000_000 && count in 1..20000)
      val suffix=expected.take(8).joinToString("") { "%02x".format(it) }
      val compact=File(dir,"bf6-$suffix.onnx")
      val md=MessageDigest.getInstance("SHA-256")
      val buf=ByteArray(131072)
      if(compact.length()==size.toLong()) {
        compact.inputStream().use { input ->
          while(true) {
            val n=input.read(buf)
            if(n<0) break
            md.update(buf,0,n)
          }
        }
        if(md.digest().contentEquals(expected)) return@use compact
      }
      check(dir.usableSpace>size+8L*1024*1024)
      val tmp=File.createTempFile("bf6-",".part",dir)
      try {
        var left=size
        RandomAccessFile(File(dir,original),"r").use { raw ->
          tmp.outputStream().buffered().use { output ->
            repeat(count) {
              val pos=data.readInt()
              var length=data.readInt()
              require(pos>=-1 && length in 1..left)
              left-=length
              if(pos>=0) raw.seek(pos.toLong())
              while(length>0) {
                val n=minOf(length,buf.size)
                if(pos<0) data.readFully(buf,0,n) else raw.readFully(buf,0,n)
                output.write(buf,0,n)
                md.update(buf,0,n)
                length-=n
              }
            }
          }
        }
        check(left==0 && md.digest().contentEquals(expected))
        check(tmp.renameTo(compact))
        compact
      } finally { tmp.delete() }
    }
}
