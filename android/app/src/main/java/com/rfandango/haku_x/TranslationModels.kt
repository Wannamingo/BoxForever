package com.rfandango.haku_x

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.*
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class ModelStatus(val label: Int) {
  CHECKING(R.string.bf_model_check),
  MISSING(R.string.bf_model_missing),
  DOWNLOADING(R.string.bf_downloading),
  READY(R.string.bf_model_ready),
  TIMEOUT(R.string.bf_model_timeout),
  NETWORK(R.string.bf_model_network),
  STORAGE(R.string.bf_model_storage),
  ERROR(R.string.bf_model_error);

  val busy get() = this == CHECKING || this == DOWNLOADING
  val action get() = when (this) {
    MISSING -> R.string.bf_model_download
    READY -> R.string.bf_model_check_again
    else -> R.string.bf_model_retry
  }
}

internal fun OpusPack.directory(app:Context)=File(app.noBackupFilesDir,"opus-v1/$id-$revision")

/** Signed-in-APK manifest, immutable HTTPS revisions, bounded writes and SHA
 * verification before atomic install. A partial HTTP file can be resumed. */
internal class TranslationModels(context:Context,val source:String,val target:String) : ModelLoader {
  private val app=context.applicationContext
  val packs=OpusRoutes.route(source,target)
  private data class FilePart(val pack:OpusPack,val name:String,val size:Long,val hash:String) {
    fun file(app:Context)=File(pack.directory(app),name)
    fun tmp(app:Context)=File(pack.directory(app),"$name.part")
  }
  private val parts=packs.flatMap { p -> listOf(
    FilePart(p,"encoder_model_quantized.onnx",p.encoderBytes,p.encoderHash),
    FilePart(p,"decoder_model_merged_quantized.onnx",p.decoderBytes,p.decoderHash)
  ) }
  val via get()=packs.size>1
  val description get()=listOfNotNull(source,if(via) "en" else null,target).joinToString(" → ") { it.uppercase() }
  val needed get()=parts.filter { it.file(app).length()!=it.size }.sumOf { it.size }
  val total get()=parts.sumOf { it.size }
  val downloaded get()=parts.sumOf { if(it.file(app).length()==it.size) it.size else it.tmp(app).length().coerceAtMost(it.size) }
  override val confirmation get()=app.getString(R.string.tr_get_pair,description,OpusRoutes.estimate(needed))
  private var job:Job?=null
  override fun close() { job?.cancel(); job=null }

  override fun check(approved:Boolean,report:(ModelStatus)->Unit) = check(approved,null,report)

  fun check(approved:Boolean,archive:Uri?,report:(ModelStatus)->Unit) {
    close()
    val scope=CoroutineScope(Dispatchers.Main.immediate)
    job=scope.launch {
      report(ModelStatus.CHECKING)
      val state=try {
        if(needed==0L) ModelStatus.READY
        else if(!approved) ModelStatus.MISSING
        else {
          report(ModelStatus.DOWNLOADING)
          withContext(Dispatchers.IO) {
            lock.withLock {
              val space=(needed-(downloaded-(total-needed))).coerceAtLeast(0)
              if(app.noBackupFilesDir.usableSpace<space+32L*1024*1024) return@withLock ModelStatus.STORAGE
              if(archive!=null) importArchive(archive)
              else for(p in parts) if(p.file(app).length()!=p.size) fetchResumable(p)
              if(needed==0L) ModelStatus.READY else ModelStatus.ERROR
            }
          }
        }
      } catch(e:CancellationException) { throw e }
      catch(e:Exception) {
        Log.w("BFModels","OPUS setup failed: ${e.javaClass.simpleName}")
        if(e is IOException && archive==null) ModelStatus.NETWORK else ModelStatus.ERROR
      }
      ensureActive()
      if(BuildConfig.DEBUG) Log.i("BFModels","$source->$target $state OPUS")
      report(state)
    }
  }

  private suspend fun copy(p:FilePart,input:InputStream,offset:Long) {
    val dst=p.tmp(app)
    val buffer=ByteArray(131072)
    var count=offset
    dst.outputStreamForAppend(offset>0).buffered().use { out ->
      while(true) {
        currentCoroutineContext().ensureActive()
        val n=input.read(buffer)
        if(n<0) break
        count+=n
        check(count<=p.size)
        out.write(buffer,0,n)
      }
    }
    if(count!=p.size) throw EOFException()
  }
  private fun File.outputStreamForAppend(append:Boolean)=FileOutputStream(this,append)
  private suspend fun finish(p:FilePart) {
    val tmp=p.tmp(app)
    val md=MessageDigest.getInstance("SHA-256")
    tmp.inputStream().use { stream ->
      val buf=ByteArray(131072)
      while(true) {
        currentCoroutineContext().ensureActive()
        val n=stream.read(buf)
        if(n<0) break
        md.update(buf,0,n)
      }
    }
    if(tmp.length()!=p.size || md.digest().joinToString("") { "%02x".format(it) }!=p.hash) {
      tmp.delete()
      error("Invalid OPUS file")
    }
    check(tmp.renameTo(p.file(app)))
  }
  private suspend fun fetchResumable(p:FilePart) {
    for(attempt in 0..2) {
      currentCoroutineContext().ensureActive()
      try {
        fetch(p)
        return
      } catch(e:IOException) {
        if(attempt==2 || e is javax.net.ssl.SSLException || e is FileNotFoundException) throw e
        if(BuildConfig.DEBUG) Log.i("BFModels","retry ${p.pack.id} from ${p.tmp(app).length()} bytes")
        delay(1500L shl attempt)
      }
    }
  }
  private suspend fun fetch(p:FilePart) {
    val dir=p.pack.directory(app)
    check(dir.mkdirs() || dir.isDirectory)
    val tmp=p.tmp(app)
    if(tmp.length()==p.size) { finish(p);return }
    val start=tmp.length().takeIf { it in 1 until p.size } ?: 0L
    val c=URL(p.pack.uri+p.name).openConnection() as HttpsURLConnection
    try {
      c.connectTimeout=20000
      c.readTimeout=35000
      c.setRequestProperty("Accept-Encoding","identity")
      if(start>0) c.setRequestProperty("Range","bytes=$start-")
      val offset=when(c.responseCode) {
        200 -> 0L
        206 -> {
          check(c.getHeaderField("Content-Range")?.startsWith("bytes $start-")==true)
          start
        }
        404 -> throw FileNotFoundException()
        else -> throw IOException("Model unavailable")
      }
      c.inputStream.use { copy(p,it,offset) }
      finish(p)
    } finally { c.disconnect() }
  }
  private suspend fun importArchive(uri:Uri) {
    ZipInputStream(requireNotNull(app.contentResolver.openInputStream(uri)).buffered()).use { zip ->
      val seen=mutableSetOf<String>()
      while(needed>0) {
        val entry=zip.nextEntry ?: break
        check(seen.add(entry.name))
        val part=parts.firstOrNull { entry.name==it.pack.id+"/"+it.name } ?: error("Wrong pair")
        val dir=part.pack.directory(app)
        check(dir.mkdirs() || dir.isDirectory)
        if(part.file(app).length()==part.size) {
          var count=0L
          val buf=ByteArray(65536)
          while(true) {
            currentCoroutineContext().ensureActive()
            val n=zip.read(buf)
            if(n<0) break
            count+=n
            check(count<=part.size)
          }
        } else {
          copy(part,zip,0)
          finish(part)
        }
      }
    }
  }
  private companion object { val lock=Mutex() }
}
