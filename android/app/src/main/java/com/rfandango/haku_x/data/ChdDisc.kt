package com.rfandango.haku_x.data

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.rfandango.haku_x.R
import java.io.IOException

/** Logical DVD sectors are shared by metadata readers and the native core. */
internal object ChdDisc {
  init { System.loadLibrary("boxforever_chd") }

  fun open(context: Context, doc: GameDocuments.Doc): ParcelFileDescriptor {
    val handle = GameSources.openRaw(context, doc.uri).use { openFd(it.fd) }
    if (handle == 0L) throw IOException(context.getString(R.string.chd_invalid_image, doc.name))
    var io: HandlerThread? = null
    try {
      val thread = HandlerThread("boxforever-chd-io").apply { start() }
      io = thread
      val bytes = length(handle)
      val callback = object : ProxyFileDescriptorCallback() {
        override fun onGetSize() = bytes

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int =
          read(handle, offset, size, data).also { result ->
            if (result < 0) {
              Log.e("hakuX-source", "CHD read failed in " + doc.name + " at " + offset)
              throw ErrnoException("CHD read", OsConstants.EIO)
            }
          }

        override fun onRelease() {
          close(handle)
          thread.quitSafely()
        }
      }
      return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(thread.looper))
    } catch (error: Exception) {
      io?.quitSafely()
      close(handle)
      throw error
    }
  }

  @JvmStatic private external fun openFd(fd: Int): Long
  @JvmStatic private external fun length(handle: Long): Long
  @JvmStatic private external fun read(handle: Long, offset: Long, size: Int, data: ByteArray): Int
  @JvmStatic private external fun close(handle: Long)
}
