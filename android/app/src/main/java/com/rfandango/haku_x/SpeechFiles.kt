package com.rfandango.haku_x


import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import java.net.URL
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object SpeechFiles {
  private const val base="https://raw.githubusercontent.com/dkaraush/tinyasr/c2e03f26442ab2e4b9e14c3919a85eede2f86d84/models/"
  private val lock=Mutex()
  private data class Part(val name:String,val size:Long,val sha:String)
  private val parts=listOf(
    Part("en-ru-uk.tzf",38257705,"78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69"),
    Part("silero_vad.onnx",2204103,"f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31")
  )
  private fun folder(c:Context)=File(c.noBackupFilesDir,"speech-v10")
  fun files(c:Context)=parts.map { File(folder(c),it.name) }
  fun ready(c:Context)=parts.all { File(folder(c),it.name).length()==it.size }
  private fun checked(c:Context,p:Part):Boolean {
    val f=File(folder(c),p.name)
    if(f.length()!=p.size) return false
    val digest=MessageDigest.getInstance("SHA-256")
    f.inputStream().buffered().use { input ->
      val buf=ByteArray(65536)
      while(true) {
        val n=input.read(buf)
        if(n<0) break
        digest.update(buf,0,n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }==p.sha
  }
  fun valid(c:Context)=parts.all { checked(c,it) }
  suspend fun install(c:Context,from:List<android.net.Uri>?=null)=withContext(Dispatchers.IO) {
    lock.withLock {
      require(from==null || from.size==2)
      val dir=folder(c)
      check(dir.mkdirs() || dir.isDirectory)
      for((i,part) in parts.withIndex()) {
        if(checked(c,part)) continue
        val tmp=File(dir,part.name+".part")
        val connection=if(from==null) (URL(base+part.name+".gz").openConnection() as HttpsURLConnection).apply {
          instanceFollowRedirects=false
          connectTimeout=15000
          readTimeout=20000
          setRequestProperty("Accept-Encoding","identity")
        } else null
        try {
          val uri=from?.firstOrNull { it.lastPathSegment?.contains(part.name)==true } ?: from?.get(i)
          val stream=if(uri!=null) requireNotNull(c.contentResolver.openInputStream(uri))
            else { check(connection!!.responseCode==200); connection.inputStream }
          val md=MessageDigest.getInstance("SHA-256")
          var total=0L
          stream.use { raw ->
            GZIPInputStream(raw.buffered()).use { zip ->
              tmp.outputStream().buffered().use { out ->
                val buffer=ByteArray(65536)
                while(true) {
                  ensureActive()
                  val n=zip.read(buffer)
                  if(n<0) break
                  total+=n
                  check(total<=part.size)
                  md.update(buffer,0,n)
                  out.write(buffer,0,n)
                }
              }
            }
          }
          check(total==part.size && md.digest().joinToString("") { "%02x".format(it) }==part.sha)
          check(tmp.renameTo(File(dir,part.name)))
        } finally { connection?.disconnect(); tmp.delete() }
      }
      check(valid(c))
    }
  }
}
