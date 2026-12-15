package com.rfandango.haku_x.online

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Test

class RoomInviteQrTest {
  @Test fun scannedCodeContainsOnlyTheInvitationLink() {
    val url = "https://qa.example/online/invite/ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmno01"
    val image = invitationQr(url)
    val scale = 4
    val width = image.width * scale
    val height = image.height * scale
    val pixels = IntArray(width * height) { i ->
      if (image[(i % width) / scale, (i / width) / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
    assertEquals(url, QRCodeReader().decode(bitmap, mapOf(DecodeHintType.PURE_BARCODE to true)).text)
  }
}
