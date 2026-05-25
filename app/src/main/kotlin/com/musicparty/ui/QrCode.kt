package com.musicparty.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Encodes a join payload (hotspot credentials / host endpoint) as a QR image for
 * tap-free joining (M5). The actual host endpoint is discovered via NSD once a
 * client is on the same network; the QR primarily conveys the offline hotspot
 * credentials so a guest can get onto that network.
 */
object QrCode {
    fun encode(contents: String, sizePx: Int = 512): ImageBitmap {
        val matrix = QRCodeWriter().encode(contents, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (matrix[x, y]) BLACK else WHITE)
            }
        }
        return bitmap.asImageBitmap()
    }

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
}

/** Join payload carried by the QR / shown as text. */
data class JoinPayload(
    val ssid: String?,
    val passphrase: String?,
    val serviceName: String = "MusicParty",
) {
    fun encode(): String = buildString {
        append("musicparty://join")
        append("?service=").append(serviceName)
        ssid?.let { append("&ssid=").append(it) }
        passphrase?.let { append("&pass=").append(it) }
    }
}
