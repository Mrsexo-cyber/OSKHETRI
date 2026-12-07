package com.example.core.payments

import android.graphics.Bitmap
import android.graphics.Color
import com.example.core.security.IdGenerator
import com.example.data.local.ShopEntity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLEncoder

data class QrMatrix(
  val size: Int,
  val modules: BooleanArray,
)

data class MerchantUpiOption(
  val label: String,
  val vpa: String,
  val merchantName: String,
  val isPrimary: Boolean,
)

object UpiQrGenerator {
  private val UPI_VPA_REGEX = Regex("^[a-zA-Z0-9.\\-_]{2,}@[a-zA-Z0-9]{2,}$")

  fun isValidUpiId(upiId: String): Boolean = UPI_VPA_REGEX.matches(upiId.trim())

  fun getMerchantUpiOptions(shop: ShopEntity?): List<MerchantUpiOption> {
    if (shop == null) return emptyList()
    val merchantName = shop.upiMerchantName.ifBlank { shop.name }.ifBlank { "OSKHETRI Store" }
    val out = mutableListOf<MerchantUpiOption>()
    if (shop.upiId.isNotBlank()) {
      out += MerchantUpiOption(
        label = "Primary UPI",
        vpa = shop.upiId.trim(),
        merchantName = merchantName,
        isPrimary = true,
      )
    }
    if (shop.altUpiId.isNotBlank() && !shop.altUpiId.equals(shop.upiId, ignoreCase = true)) {
      out += MerchantUpiOption(
        label = "Alternative UPI",
        vpa = shop.altUpiId.trim(),
        merchantName = merchantName,
        isPrimary = false,
      )
    }
    return out
  }

  fun newUniqueTransactionRef(prefix: String = "OSK"): String = IdGenerator.newReferenceNumber(prefix)

  fun buildUpiUri(
    upiId: String,
    payeeName: String,
    amountPaise: Long,
    transactionNote: String,
    transactionRef: String,
  ): String {
    val cleanUpi = upiId.trim()
    require(isValidUpiId(cleanUpi)) { "Configure a valid Store UPI ID in Settings (e.g. kirana@okaxis)." }
    require(amountPaise > 0L) { "UPI QR amount must be greater than ₹0." }
    val rupees = BigDecimal(amountPaise)
      .divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
      .toPlainString()
    val encName = URLEncoder.encode(payeeName.ifBlank { "OSKHETRI Store" }.take(50), "UTF-8")
    val encNote = URLEncoder.encode(transactionNote.ifBlank { "Kirana Bill Payment" }.take(60), "UTF-8")
    val encRef = URLEncoder.encode(transactionRef.ifBlank { newUniqueTransactionRef() }.take(35), "UTF-8")
    return "upi://pay?pa=$cleanUpi&pn=$encName&am=$rupees&cu=INR&tn=$encNote&tr=$encRef"
  }

  fun encodeQrMatrix(content: String, sizePx: Int = 256): QrMatrix {
    val hints = mapOf(
      EncodeHintType.MARGIN to 2,
      EncodeHintType.CHARACTER_SET to "UTF-8",
    )
    val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val w = bitMatrix.width
    val h = bitMatrix.height
    val modules = BooleanArray(w * h)
    for (y in 0 until h) {
      for (x in 0 until w) {
        modules[y * w + x] = bitMatrix.get(x, y)
      }
    }
    return QrMatrix(size = w, modules = modules)
  }

  fun renderQrBitmap(content: String, sizePx: Int = 420): Bitmap {
    val matrix = encodeQrMatrix(content, sizePx)
    val w = matrix.size
    val pixels = IntArray(w * w)
    val fg = Color.rgb(0x20, 0x25, 0x22) // OSKHETRI Graphite #202522
    val bg = Color.WHITE
    for (i in pixels.indices) {
      pixels[i] = if (matrix.modules[i]) fg else bg
    }
    return Bitmap.createBitmap(pixels, w, w, Bitmap.Config.ARGB_8888)
  }
}
