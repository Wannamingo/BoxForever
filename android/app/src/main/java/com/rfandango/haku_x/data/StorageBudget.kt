package com.rfandango.haku_x.data

import android.content.Context
import com.rfandango.haku_x.R

internal object StorageBudget {
  const val MB=1048576L
  fun required(bytes:Long):Long {
    require(bytes>=0)
    return Math.addExact(bytes,maxOf(16*MB,bytes/20))
  }
  fun checkSpace(context:Context,bytes:Long) {
    val need=required(bytes)
    val free=context.filesDir.usableSpace
    if(free<need) throw java.io.IOException(context.getString(R.string.storage327,(need+MB-1)/MB,free/MB))
  }
}
