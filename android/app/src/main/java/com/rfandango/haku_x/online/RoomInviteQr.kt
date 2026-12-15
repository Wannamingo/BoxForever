package com.rfandango.haku_x.online

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.rfandango.haku_x.R

internal fun invitationQr(url: String): BitMatrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0)

@Composable
internal fun RoomInviteQrDialog(url: String, onDismiss: () -> Unit) {
  val bitmap = remember(url) {
    try {
      val matrix = invitationQr(url)
      val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
      }
      Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    } catch (_: WriterException) {
      null
    } catch (_: IllegalArgumentException) {
      null
    }
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.online_room_invite_qr)) },
    text = {
      if (bitmap == null) {
        Text(stringResource(R.string.online_room_invite_qr_failed))
      } else {
        Image(bitmap, stringResource(R.string.online_room_invite_qr_description),
          Modifier.widthIn(max = 240.dp).aspectRatio(1f), filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
      }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
  )
}
