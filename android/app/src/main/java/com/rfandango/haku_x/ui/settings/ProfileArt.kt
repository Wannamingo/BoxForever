package com.rfandango.haku_x.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.painterResource
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.GraphicsProfile

/** Keep the nucleus on the right and reserve the lower left for the localized labels. */
@Composable
internal fun ProfileArt(profile: GraphicsProfile, modifier: Modifier) {
  val artwork = when (profile) {
    GraphicsProfile.PERFORMANCE -> R.drawable.bf_nucleus_speed
    GraphicsProfile.BALANCED -> R.drawable.bf_nucleus_balanced
    GraphicsProfile.QUALITY -> R.drawable.bf_nucleus_quality
    GraphicsProfile.ECONOMY -> return // Separate text action.
  }
  val painter = painterResource(artwork)
  // The profile row queries intrinsic heights. Only draw at the tile's final size.
  Spacer(modifier.drawWithCache {
    val shadow = Color(0xff000307)
    val width = size.height * (16f / 9f)
    val artSize = Size(width, size.height)
    val gap = size.width - width
    val left = if (gap > 0) gap else gap * 0.71f
    val shade = Brush.verticalGradient(
      0.39f to Color.Transparent, 1f to shadow.copy(alpha = 0.62f)
    )
    val edge = if (gap > 0) Brush.horizontalGradient(
      listOf(shadow, Color.Transparent), startX = left, endX = left + width * 0.26f
    ) else null
    onDrawBehind {
      drawRect(shadow)
      translate(left = left) {
        with(painter) { draw(artSize) }
      }
      if (edge != null) drawRect(edge)
      drawRect(shade)
    }
  })
}

@Composable
internal fun CenterMark(mark: Mark, ink: Color, modifier: Modifier) {
  Canvas(modifier) {
    scale(size.width / 24f, size.height / 24f, Offset.Zero) {
      val stroke = Stroke(1.8f, cap=StrokeCap.Round)
      fun segment(x:Int,y:Int,u:Int,v:Int) = drawLine(ink,Offset(x.toFloat(),y.toFloat()),Offset(u.toFloat(),v.toFloat()),1.8f,StrokeCap.Round)
      fun box(x:Int,y:Int,w:Int,h:Int) = drawRoundRect(ink,Offset(x.toFloat(),y.toFloat()),
        Size(w.toFloat(),h.toFloat()),androidx.compose.ui.geometry.CornerRadius(2f),style=stroke)
      fun ring(x:Int,y:Int,r:Float) = drawCircle(ink,r,Offset(x.toFloat(),y.toFloat()),style=stroke)
      when(mark) {
        Mark.CHIP -> {
          box(5,5,14,14); box(9,9,6,6)
          for(i in 8..16 step 4){ segment(2,i,5,i);segment(19,i,22,i);segment(i,2,i,5);segment(i,19,i,22) }
        }
        Mark.DISPLAY -> { box(2,4,20,13);segment(8,21,16,21);segment(12,17,12,21) }
        Mark.FRAME -> { box(3,4,18,16);segment(7,12,17,12);segment(7,12,9,10);segment(17,12,15,14) }
        Mark.TRANSLATION -> {
          // 文 / A, drawn on the same grid as the other category marks.
          segment(8, 2, 8, 5)
          segment(2, 5, 15, 5)
          drawPath(Path().apply {
            moveTo(12f, 5f)
            quadraticTo(10f, 13f, 3f, 16f)
            moveTo(5f, 8f)
            quadraticTo(7f, 12f, 11f, 14f)
          }, ink, style = stroke)
          segment(12, 21, 17, 9)
          segment(17, 9, 22, 21)
          segment(14, 17, 20, 17)
        }
        Mark.MENU -> for (y in 6..18 step 6) segment(3, y, 21, y)
        Mark.GRID -> for(x in listOf(3,14))for(y in listOf(3,14))box(x,y,7,7)
        Mark.LAYERS -> { segment(2,8,12,3);segment(12,3,22,8)
          for(y in 8..16 step 4){segment(2,y,12,y+5);segment(12,y+5,22,y)} }
        Mark.GAUGE -> { drawArc(ink,150f,240f,false,Offset(2f,4f),Size(20f,20f),style=stroke)
          segment(4,19,20,19);segment(12,14,17,8);ring(12,14,1f) }
        Mark.SUN -> {ring(12,12,4f);for(i in 0..7)rotate(i*45f,Offset(12f,12f)){segment(12,2,12,4)} }
        Mark.DISK -> {box(3,4,18,16);segment(3,13,21,13);segment(7,16,9,16)}
        Mark.PAD -> {box(2,6,20,13);segment(5,12,10,12);segment(8,10,8,14);ring(15,13,.6f);ring(18,10,.6f)}
        Mark.KEYS -> {box(2,5,20,14);for(x in 6..18 step 4)segment(x,9,x,10);segment(8,15,16,15)}
        Mark.SLIDERS -> for(i in 0..2){val x=if(i==1)15 else 9;val y=6+i*6
          segment(3,y,x-2,y);ring(x,y,2f);segment(x+2,y,21,y)}
        Mark.PLAY -> {segment(6,4,6,20);segment(6,4,19,12);segment(6,20,19,12)}
        Mark.AUDIO -> for(i in 0..4){val h=listOf(2,6,9,5,3)[i];segment(4+i*4,12-h,4+i*4,12+h)}
        Mark.FOLDER -> {box(2,7,20,12);segment(3,7,3,4);segment(3,4,9,4);segment(9,4,12,7)}
        Mark.INFO -> {ring(12,12,9f);segment(12,11,12,16);segment(12,7,12,7)}
        Mark.CLOUD -> drawPath(Path().apply {
          moveTo(6f,19f);cubicTo(0f,19f,0f,10f,6f,10f);cubicTo(7f,1f,18f,2f,18f,10f)
          cubicTo(24f,10f,24f,19f,18f,19f);close()
        },ink,style=stroke)
      }
    }
  }
}
