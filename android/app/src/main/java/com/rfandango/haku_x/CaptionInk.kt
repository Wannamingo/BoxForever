package com.rfandango.haku_x

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** Reused, bounded scratch buffers. Called off the UI thread for a weak reading. */
internal class CaptionInk {
  private var result:Bitmap?=null
  private var pixels=IntArray(0)
  private var brightness=IntArray(0)
  fun enhance(src:Bitmap,small:Boolean):Bitmap {
    val scale=if(small) minOf(2f,1440f/src.width,640f/src.height) else 1f
    val w=(src.width*scale).toInt()
    val h=(src.height*scale).toInt()
    val out=result?.takeIf { it.width==w && it.height==h } ?: run {
      result?.recycle()
      Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also { result=it }
    }
    Canvas(out).drawBitmap(src,null,Rect(0,0,w,h),Paint(Paint.FILTER_BITMAP_FLAG))
    if(pixels.size<w*h) { pixels=IntArray(w*h); brightness=IntArray(w*h) }
    out.getPixels(pixels,0,w,0,0,w,h)
    val hist=IntArray(256)
    for(i in 0 until w*h) {
      val c=pixels[i]
      val r=c shr 16 and 255
      val g=c shr 8 and 255
      val b=c and 255
      val l=(r+2*g+b+2*maxOf(r,g,b))/6
      brightness[i]=l
      hist[l]++
    }
    var n=0
    var white=255
    while(white>0 && n<w*h/50) n+=hist[white--]
    val threshold=(white-55).coerceIn(90,190)
    for(i in 0 until w*h) {
      val x=brightness[i]
      val edge=if(i>w && i<w*(h-1)-1 && i%w in 1 until w-1)
        (4*x-brightness[i-1]-brightness[i+1]-brightness[i-w]-brightness[i+w])/5 else 0
      val l=(128+(x-threshold)*3+edge).coerceIn(0,255)
      pixels[i]=0xff000000.toInt() or (l*0x010101)
    }
    out.setPixels(pixels,0,w,0,0,w,h)
    return out
  }
}
