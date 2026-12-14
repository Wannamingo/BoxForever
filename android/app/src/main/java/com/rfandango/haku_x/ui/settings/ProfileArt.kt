package com.rfandango.haku_x.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.rotate
import com.rfandango.haku_x.data.GraphicsProfile
import kotlin.random.Random

/** Small vector landscapes. Only the terrain varies between profiles, the active theme owns the focus ring. */
@Composable
internal fun ProfileArt(profile: GraphicsProfile, modifier: Modifier) {
  Canvas(modifier) {
    val desert = profile == GraphicsProfile.PERFORMANCE
    val alpine = profile == GraphicsProfile.QUALITY
    val palette = when {
      desert -> listOf(0x442437, 0xf19660, 0xffdc91, 0xbc5846, 0x7f3837, 0x4b2830, 0x251c29, 0xffaf66)
      alpine -> listOf(0x183657, 0x799bda, 0xdcf6ff, 0x7893b3, 0x416187, 0x283e61, 0x112039, 0x95dafa)
      else -> listOf(0x0e4544, 0xa6c76b, 0xf2ffc2, 0x608352, 0x315f46, 0x1d4739, 0x0d2e2f, 0xdbff78)
    }.map { Color(it or 0xff000000.toInt()) }
    scale(size.width / 240f, size.height / 160f, Offset.Zero) {
      fun shape(ink: Int, vararg points: Int) {
        val path = Path().apply {
          moveTo(points[0].toFloat(), points[1].toFloat())
          for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i + 1].toFloat())
          close()
        }
        drawPath(path, palette[ink])
      }
      fun ridge(ink: Int, vararg points: Int) = shape(ink, 0,160, *points, 240,160)
      val canvas = Size(240f,160f)
      drawRect(Brush.verticalGradient(palette.take(3), endY = 138f), size = canvas)
      val sun = when { desert -> Offset(161f,48f); alpine -> Offset(64f,45f); else -> Offset(117f,52f) }
      drawCircle(Brush.radialGradient(listOf(palette[2].copy(alpha=.72f), Color.Transparent), sun, 70f), 70f, sun)
      drawCircle(palette[2], if (alpine) 17f else 22f, sun)
      val random = Random(87)
      repeat(32) {
        drawRect(palette[2].copy(alpha=.35f), Offset(random.nextFloat()*240, random.nextFloat()*44), Size(1.2f,.9f))
      }
      repeat(11) {
        drawRect(palette[2].copy(alpha=.16f), Offset(random.nextFloat()*240,23+random.nextFloat()*41), Size(random.nextFloat()*62,1.3f))
      }
      when {
        desert -> {
          ridge(3, 0,62, 44,56, 81,58, 112,72, 170,75, 192,64, 240,50)
          ridge(4, 0,57, 43,65, 58,55, 64,29, 75,28, 78,40, 86,42, 90,59, 125,79, 184,75, 204,58, 240,56)
          shape(1, 75,28, 78,40, 86,42, 90,59, 106,68, 85,61, 82,45, 76,43)
          ridge(5, 0,24, 25,28, 33,57, 50,68, 115,82, 179,79, 198,69, 205,40, 222,40, 228,29, 240,26)
          ridge(6, 0,55, 56,84, 111,89, 169,86, 213,74, 240,57)
          shape(7, 0,133, 116,85, 165,81, 122,86, 0,152)
          shape(1, 125,160, 155,96, 176,83, 163,98, 170,160)
        }
        alpine -> {
          ridge(3, 0,49, 35,66, 82,48, 117,63, 175,39, 224,46, 240,30)
          ridge(4, 0,66, 25,54, 69,78, 112,43, 125,49, 157,15, 174,41, 181,38, 221,71, 240,65)
          shape(2, 71,78, 112,43, 125,49, 157,15, 174,41, 163,34, 165,45, 153,31, 139,53, 141,42, 120,68, 110,54)
          shape(3, 157,15, 180,73, 164,52, 150,70, 161,43)
          ridge(5, 0,50, 29,63, 42,59, 105,93, 135,73, 158,79, 216,50, 240,56)
          ridge(6, 0,66, 101,100, 146,98, 191,75, 223,78, 240,70)
          shape(7, 123,91, 155,89, 147,91, 198,95, 134,97, 170,102, 79,105, 121,99, 102,96, 161,95)
        }
        else -> {
          ridge(3, 0,25, 31,46, 67,34, 97,60, 112,57, 127,65, 165,43, 204,58, 240,31)
          ridge(4, 0,33, 33,44, 64,61, 87,58, 126,78, 155,65, 173,65, 205,37, 240,40)
          ridge(5, 0,53, 51,62, 77,78, 112,83, 157,81, 187,64, 240,45)
          ridge(6, 0,65, 75,83, 139,84, 198,73, 240,61)
          drawPath(Path().apply {
            moveTo(132f,82f)
            cubicTo(59f,90f,225f,93f,131f,105f)
            cubicTo(85f,109f,48f,119f,67f,140f)
          },palette[7],style=Stroke(3f))
          fun pine(x:Int, h:Int) {
            for (i in 0..2) {
              val w = h * (12 + 5*i) / 100
              val base = 94 - h/2 + i*h/4
              shape(6, x,94-h+i*h/5, x-w,base, x+w,base)
            }
          }
          for (x in 0..240 step 4) if (x < 85 || x > 167) pine(x,random.nextInt(12,40))
          pine(23,67); pine(212,61)
        }
      }
      drawRect(Brush.verticalGradient(0f to Color.Transparent,.36f to Color.Transparent,
        .7f to Color(0xcc080e14),1f to Color(0xff080e14),endY=160f),size=canvas)
    }
  }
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
