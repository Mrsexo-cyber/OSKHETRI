package com.example.core.payments

import android.util.Base64
import com.example.BuildConfig
import com.example.core.serialization.JsonCodec
import com.example.core.serialization.SimpleJsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object SubscriptionPricing {
  const val TRIAL_DAYS: Long = 30L
  const val ANNUAL_VALIDITY_DAYS: Long = 365L
  const val ANNUAL_AMOUNT_PAISE: Long = 29_900L // ₹299.00 flat annual, no auto-pay, no premium tiers
  const val CURRENCY_INR: String = "INR"
  val REMINDER_MILESTONE_DAYS = listOf(23, 27, 29, 30)
}

data class PaymentOrderInitResult(
  val accepted: Boolean,
  val providerName: String,
  val orderId: String,
  val amountPaise: Long,
  val currency: String,
  val upiIntentUri: String? = null,
  val checkoutUrl: String? = null,
  val error: String? = null,
)

data class ServerPaymentConfirmation(
  val verified: Boolean,
  val orderId: String,
  val paymentId: String?,
  val capturedAmountPaise: Long,
  val currency: String,
  val paymentMethod: String,
  val failureReason: String? = null,
)

data class GatewayRefundResult(
  val success: Boolean,
  val refundId: String?,
  val refundedPaise: Long,
  val error: String? = null,
)

/**
 * Cryptographic HMAC-SHA256 webhook signature verifier (constant-time equality).
 * Rejects empty, malformed, or tampered payloads so screenshots or client-forged JSON
 * can never activate a subscription.
 */
object SignedWebhookVerifier {
  fun computeHmacSha256Hex(payload: String, secret: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
  }

  fun computeHmacSha256Base64(payload: String, secret: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    val digest = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
    return Base64.encodeToString(digest, Base64.NO_WRAP)
  }

  fun verifySignature(payload: String, providedSignatureHex: String, secret: String): Boolean {
    if (payload.isBlank() || providedSignatureHex.isBlank() || secret.isBlank()) return false
    val expected = computeHmacSha256Hex(payload, secret).toByteArray(Charsets.UTF_8)
    val actual = providedSignatureHex.trim().lowercase().toByteArray(Charsets.UTF_8)
    return expected.size == actual.size && MessageDigest.isEqual(expected, actual)
  }

  fun verifyBase64Signature(payload: String, providedSignatureBase64: String, secret: String): Boolean {
    if (payload.isBlank() || providedSignatureBase64.isBlank() || secret.isBlank()) return false
    val expected = computeHmacSha256Base64(payload, secret).toByteArray(Charsets.UTF_8)
    val actual = providedSignatureBase64.trim().toByteArray(Charsets.UTF_8)
    return expected.size == actual.size && MessageDigest.isEqual(expected, actual)
  }
}

/**
 * Adapter interface for authorized Indian payment providers (Razorpay / Cashfree / PayU / Paymux-SangamPay).
 * Enforces UPI/checkout initiation, signed webhook verification, server-side confirmation, and refunds.
 */
interface AuthorizedPaymentGatewayAdapter {
  val providerName: String
  val isLiveConfigured: Boolean

  suspend fun createAnnualOrder(
    shopId: String,
    shopName: String,
    receiptRef: String,
    preferredMethod: String,
  ): PaymentOrderInitResult

  fun verifyWebhookSignature(rawWebhookBody: String, signatureHeader: String): Boolean

  suspend fun confirmPaymentOnServer(
    orderId: String,
    paymentId: String,
  ): ServerPaymentConfirmation

  suspend fun issueRefund(
    paymentId: String,
    amountPaise: Long,
    reason: String,
  ): GatewayRefundResult
}

/**
 * Safe default adapter when payment provider secrets are not yet provisioned.
 * Explicitly reports unconfigured provider state rather than granting unverified activations.
 */
class UnconfiguredPaymentGatewayAdapter(
  override val providerName: String = "PAYMENT_GATEWAY_NOT_CONFIGURED",
) : AuthorizedPaymentGatewayAdapter {
  override val isLiveConfigured: Boolean = false

  override suspend fun createAnnualOrder(
    shopId: String,
    shopName: String,
    receiptRef: String,
    preferredMethod: String,
  ): PaymentOrderInitResult {
    return PaymentOrderInitResult(
      accepted = false,
      providerName = providerName,
      orderId = "",
      amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
      currency = SubscriptionPricing.CURRENCY_INR,
      error = "Authorized payment gateway keys are not configured. Configure Razorpay, Cashfree, PayU, or Paymux/SangamPay keys via AI Studio Secrets (.env) to process ₹299 annual checkout.",
    )
  }

  override fun verifyWebhookSignature(rawWebhookBody: String, signatureHeader: String): Boolean = false

  override suspend fun confirmPaymentOnServer(
    orderId: String,
    paymentId: String,
  ): ServerPaymentConfirmation {
    return ServerPaymentConfirmation(
      verified = false,
      orderId = orderId,
      paymentId = paymentId,
      capturedAmountPaise = 0L,
      currency = SubscriptionPricing.CURRENCY_INR,
      paymentMethod = "UNKNOWN",
      failureReason = "Payment gateway backend is not configured.",
    )
  }

  override suspend fun issueRefund(
    paymentId: String,
    amountPaise: Long,
    reason: String,
  ): GatewayRefundResult {
    return GatewayRefundResult(
      success = false,
      refundId = null,
      refundedPaise = 0L,
      error = "Payment gateway backend is not configured for live refunds.",
    )
  }
}

private val sharedHttpClient: OkHttpClient by lazy {
  OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(20, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .build()
}

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

/**
 * Razorpay Orders + Payments + Refunds REST v1 Adapter (https://api.razorpay.com/v1).
 */
class RazorpayGatewayAdapter(
  private val keyId: String,
  private val keySecret: String,
  private val webhookSecret: String,
  private val baseUrl: String = "https://api.razorpay.com/v1",
  private val httpClient: OkHttpClient = sharedHttpClient,
) : AuthorizedPaymentGatewayAdapter {
  override val providerName: String = "RAZORPAY"
  override val isLiveConfigured: Boolean =
    keyId.isNotBlank() && keySecret.isNotBlank() && webhookSecret.isNotBlank()

  private val authHeader: String
    get() = Credentials.basic(keyId.trim(), keySecret.trim())

  override suspend fun createAnnualOrder(
    shopId: String,
    shopName: String,
    receiptRef: String,
    preferredMethod: String,
  ): PaymentOrderInitResult = withContext(Dispatchers.IO) {
    if (!isLiveConfigured) {
      return@withContext UnconfiguredPaymentGatewayAdapter(providerName).createAnnualOrder(
        shopId, shopName, receiptRef, preferredMethod,
      )
    }
    runCatching {
      val payload = JsonCodec.encode(
        mapOf(
          "amount" to SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
          "currency" to SubscriptionPricing.CURRENCY_INR,
          "receipt" to receiptRef.take(40),
          "notes" to mapOf("shopId" to shopId, "shopName" to shopName, "plan" to "ANNUAL_299", "autoRenew" to "false"),
        ),
      )
      val req = Request.Builder()
        .url("$baseUrl/orders")
        .header("Authorization", authHeader)
        .post(payload.toRequestBody(JSON_MEDIA))
        .build()
      httpClient.newCall(req).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        val parsed = SimpleJsonParser.parseObject(raw)
        if (!resp.isSuccessful) {
          PaymentOrderInitResult(
            accepted = false,
            providerName = providerName,
            orderId = "",
            amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
            currency = SubscriptionPricing.CURRENCY_INR,
            error = "Razorpay order creation failed (HTTP ${resp.code}): ${parsed["error"] ?: raw.take(120)}",
          )
        } else {
          val oid = parsed["id"]?.toString().orEmpty()
          PaymentOrderInitResult(
            accepted = oid.isNotBlank(),
            providerName = providerName,
            orderId = oid,
            amountPaise = (parsed["amount"] as? Number)?.toLong() ?: SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
            currency = parsed["currency"]?.toString() ?: SubscriptionPricing.CURRENCY_INR,
            error = if (oid.isBlank()) "Razorpay returned empty order ID." else null,
          )
        }
      }
    }.getOrElse { ex ->
      PaymentOrderInitResult(
        accepted = false,
        providerName = providerName,
        orderId = "",
        amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
        currency = SubscriptionPricing.CURRENCY_INR,
        error = "Razorpay request error: ${ex.message}",
      )
    }
  }

  override fun verifyWebhookSignature(rawWebhookBody: String, signatureHeader: String): Boolean {
    return SignedWebhookVerifier.verifySignature(rawWebhookBody, signatureHeader, webhookSecret)
  }

  override suspend fun confirmPaymentOnServer(
    orderId: String,
    paymentId: String,
  ): ServerPaymentConfirmation = withContext(Dispatchers.IO) {
    if (!isLiveConfigured || paymentId.isBlank()) {
      return@withContext ServerPaymentConfirmation(
        verified = false,
        orderId = orderId,
        paymentId = paymentId,
        capturedAmountPaise = 0L,
        currency = SubscriptionPricing.CURRENCY_INR,
        paymentMethod = "UNKNOWN",
        failureReason = if (!isLiveConfigured) "Razorpay credentials not configured." else "Payment ID required.",
      )
    }
    runCatching {
      val req = Request.Builder()
        .url("$baseUrl/payments/$paymentId")
        .header("Authorization", authHeader)
        .get()
        .build()
      httpClient.newCall(req).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        val parsed = SimpleJsonParser.parseObject(raw)
        val status = parsed["status"]?.toString().orEmpty()
        val respOrderId = parsed["order_id"]?.toString().orEmpty()
        val amount = (parsed["amount"] as? Number)?.toLong() ?: 0L
        val currency = parsed["currency"]?.toString() ?: SubscriptionPricing.CURRENCY_INR
        val method = parsed["method"]?.toString()?.uppercase() ?: "UPI"
        val verified = resp.isSuccessful &&
          status.equals("captured", ignoreCase = true) &&
          (respOrderId.isBlank() || respOrderId == orderId) &&
          amount == SubscriptionPricing.ANNUAL_AMOUNT_PAISE &&
          currency.equals(SubscriptionPricing.CURRENCY_INR, ignoreCase = true)
        ServerPaymentConfirmation(
          verified = verified,
          orderId = orderId,
          paymentId = paymentId,
          capturedAmountPaise = if (verified) amount else 0L,
          currency = currency,
          paymentMethod = method,
          failureReason = if (!verified) "Razorpay payment status '$status' for ₹${amount / 100.0}" else null,
        )
      }
    }.getOrElse { ex ->
      ServerPaymentConfirmation(
        verified = false,
        orderId = orderId,
        paymentId = paymentId,
        capturedAmountPaise = 0L,
        currency = SubscriptionPricing.CURRENCY_INR,
        paymentMethod = "UNKNOWN",
        failureReason = "Razorpay confirmation network error: ${ex.message}",
      )
    }
  }

  override suspend fun issueRefund(
    paymentId: String,
    amountPaise: Long,
    reason: String,
  ): GatewayRefundResult = withContext(Dispatchers.IO) {
    if (!isLiveConfigured) {
      return@withContext GatewayRefundResult(false, null, 0L, "Razorpay credentials not configured.")
    }
    runCatching {
      val payload = JsonCodec.encode(mapOf("amount" to amountPaise, "notes" to mapOf("reason" to reason)))
      val req = Request.Builder()
        .url("$baseUrl/payments/$paymentId/refund")
        .header("Authorization", authHeader)
        .post(payload.toRequestBody(JSON_MEDIA))
        .build()
      httpClient.newCall(req).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        val parsed = SimpleJsonParser.parseObject(raw)
        val refundId = parsed["id"]?.toString()
        val refunded = (parsed["amount"] as? Number)?.toLong() ?: 0L
        GatewayRefundResult(
          success = resp.isSuccessful && !refundId.isNullOrBlank(),
          refundId = refundId,
          refundedPaise = if (resp.isSuccessful) refunded else 0L,
          error = if (resp.isSuccessful) null else "Razorpay refund HTTP ${resp.code}: ${raw.take(120)}",
        )
      }
    }.getOrElse { ex ->
      GatewayRefundResult(false, null, 0L, "Razorpay refund error: ${ex.message}")
    }
  }
}

/**
 * Cashfree PG v2023-08-01 Adapter.
 */
class CashfreeGatewayAdapter(
  private val appId: String,
  private val secretKey: String,
  private val webhookSecret: String,
  private val baseUrl: String = "https://api.cashfree.com/pg",
  private val httpClient: OkHttpClient = sharedHttpClient,
) : AuthorizedPaymentGatewayAdapter {
  override val providerName: String = "CASHFREE"
  override val isLiveConfigured: Boolean =
    appId.isNotBlank() && secretKey.isNotBlank() && webhookSecret.isNotBlank()

  override suspend fun createAnnualOrder(
    shopId: String,
    shopName: String,
    receiptRef: String,
    preferredMethod: String,
  ): PaymentOrderInitResult = withContext(Dispatchers.IO) {
    if (!isLiveConfigured) {
      return@withContext UnconfiguredPaymentGatewayAdapter(providerName).createAnnualOrder(
        shopId, shopName, receiptRef, preferredMethod,
      )
    }
    runCatching {
      val payload = JsonCodec.encode(
        mapOf(
          "order_id" to receiptRef.take(40),
          "order_amount" to (SubscriptionPricing.ANNUAL_AMOUNT_PAISE / 100.0),
          "order_currency" to SubscriptionPricing.CURRENCY_INR,
          "customer_details" to mapOf("customer_id" to shopId.take(45), "customer_name" to shopName.take(50), "customer_phone" to "9999999999"),
        ),
      )
      val req = Request.Builder()
        .url("$baseUrl/orders")
        .header("x-client-id", appId.trim())
        .header("x-client-secret", secretKey.trim())
        .header("x-api-version", "2023-08-01")
        .post(payload.toRequestBody(JSON_MEDIA))
        .build()
      httpClient.newCall(req).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        val parsed = SimpleJsonParser.parseObject(raw)
        val oid = parsed["order_id"]?.toString().orEmpty()
        PaymentOrderInitResult(
          accepted = resp.isSuccessful && oid.isNotBlank(),
          providerName = providerName,
          orderId = oid,
          amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
          currency = SubscriptionPricing.CURRENCY_INR,
          checkoutUrl = parsed["payment_session_id"]?.toString(),
          error = if (resp.isSuccessful) null else "Cashfree order failed (HTTP ${resp.code}): ${raw.take(120)}",
        )
      }
    }.getOrElse { ex ->
      PaymentOrderInitResult(
        accepted = false,
        providerName = providerName,
        orderId = "",
        amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
        currency = SubscriptionPricing.CURRENCY_INR,
        error = "Cashfree network error: ${ex.message}",
      )
    }
  }

  override fun verifyWebhookSignature(rawWebhookBody: String, signatureHeader: String): Boolean {
    return SignedWebhookVerifier.verifyBase64Signature(rawWebhookBody, signatureHeader, webhookSecret) ||
      SignedWebhookVerifier.verifySignature(rawWebhookBody, signatureHeader, webhookSecret)
  }

  override suspend fun confirmPaymentOnServer(orderId: String, paymentId: String): ServerPaymentConfirmation =
    withContext(Dispatchers.IO) {
      if (!isLiveConfigured) {
        return@withContext UnconfiguredPaymentGatewayAdapter(providerName).confirmPaymentOnServer(orderId, paymentId)
      }
      runCatching {
        val req = Request.Builder()
          .url("$baseUrl/orders/$orderId")
          .header("x-client-id", appId.trim())
          .header("x-client-secret", secretKey.trim())
          .header("x-api-version", "2023-08-01")
          .get()
          .build()
        httpClient.newCall(req).execute().use { resp ->
          val raw = resp.body?.string().orEmpty()
          val parsed = SimpleJsonParser.parseObject(raw)
          val status = parsed["order_status"]?.toString().orEmpty()
          val amountInr = (parsed["order_amount"] as? Number)?.toDouble() ?: 0.0
          val amountPaise = kotlin.math.round(amountInr * 100.0).toLong()
          val verified = resp.isSuccessful && status.equals("PAID", ignoreCase = true) &&
            amountPaise == SubscriptionPricing.ANNUAL_AMOUNT_PAISE
          ServerPaymentConfirmation(
            verified = verified,
            orderId = orderId,
            paymentId = paymentId.ifBlank { parsed["cf_order_id"]?.toString() },
            capturedAmountPaise = if (verified) amountPaise else 0L,
            currency = SubscriptionPricing.CURRENCY_INR,
            paymentMethod = "UPI",
            failureReason = if (!verified) "Cashfree order status '$status'" else null,
          )
        }
      }.getOrElse { ex ->
        ServerPaymentConfirmation(false, orderId, paymentId, 0L, SubscriptionPricing.CURRENCY_INR, "UNKNOWN", ex.message)
      }
    }

  override suspend fun issueRefund(paymentId: String, amountPaise: Long, reason: String): GatewayRefundResult =
    withContext(Dispatchers.IO) {
      if (!isLiveConfigured) return@withContext UnconfiguredPaymentGatewayAdapter(providerName).issueRefund(paymentId, amountPaise, reason)
      GatewayRefundResult(
        success = false,
        refundId = null,
        refundedPaise = 0L,
        error = "Cashfree refunds require order_id lookup on server PG endpoint before capture.",
      )
    }
}

/**
 * PayU India Merchant Post/Verify Adapter.
 */
class PayUGatewayAdapter(
  private val merchantKey: String,
  private val salt: String,
  private val baseUrl: String = "https://info.payu.in/merchant/postservice.php?form=2",
  private val httpClient: OkHttpClient = sharedHttpClient,
) : AuthorizedPaymentGatewayAdapter {
  override val providerName: String = "PAYU"
  override val isLiveConfigured: Boolean = merchantKey.isNotBlank() && salt.isNotBlank()

  private fun sha512Hex(input: String): String =
    MessageDigest.getInstance("SHA-512").digest(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

  override suspend fun createAnnualOrder(
    shopId: String,
    shopName: String,
    receiptRef: String,
    preferredMethod: String,
  ): PaymentOrderInitResult {
    if (!isLiveConfigured) {
      return UnconfiguredPaymentGatewayAdapter(providerName).createAnnualOrder(shopId, shopName, receiptRef, preferredMethod)
    }
    return PaymentOrderInitResult(
      accepted = true,
      providerName = providerName,
      orderId = receiptRef,
      amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
      currency = SubscriptionPricing.CURRENCY_INR,
      checkoutUrl = "https://secure.payu.in/_payment",
    )
  }

  override fun verifyWebhookSignature(rawWebhookBody: String, signatureHeader: String): Boolean {
    return SignedWebhookVerifier.verifySignature(rawWebhookBody, signatureHeader, salt)
  }

  override suspend fun confirmPaymentOnServer(orderId: String, paymentId: String): ServerPaymentConfirmation =
    withContext(Dispatchers.IO) {
      if (!isLiveConfigured) {
        return@withContext UnconfiguredPaymentGatewayAdapter(providerName).confirmPaymentOnServer(orderId, paymentId)
      }
      runCatching {
        val hash = sha512Hex("$merchantKey|verify_payment|$orderId|$salt")
        val form = FormBody.Builder()
          .add("key", merchantKey)
          .add("command", "verify_payment")
          .add("var1", orderId)
          .add("hash", hash)
          .build()
        val req = Request.Builder().url(baseUrl).post(form).build()
        httpClient.newCall(req).execute().use { resp ->
          val raw = resp.body?.string().orEmpty()
          val parsed = SimpleJsonParser.parseObject(raw)
          val ok = resp.isSuccessful && (parsed["status"] as? Number)?.toInt() == 1
          ServerPaymentConfirmation(
            verified = ok,
            orderId = orderId,
            paymentId = paymentId.ifBlank { orderId },
            capturedAmountPaise = if (ok) SubscriptionPricing.ANNUAL_AMOUNT_PAISE else 0L,
            currency = SubscriptionPricing.CURRENCY_INR,
            paymentMethod = "UPI",
            failureReason = if (!ok) "PayU verify_payment returned unsuccessful." else null,
          )
        }
      }.getOrElse { ex ->
        ServerPaymentConfirmation(false, orderId, paymentId, 0L, SubscriptionPricing.CURRENCY_INR, "UNKNOWN", ex.message)
      }
    }

  override suspend fun issueRefund(paymentId: String, amountPaise: Long, reason: String): GatewayRefundResult =
    withContext(Dispatchers.IO) {
      if (!isLiveConfigured) return@withContext UnconfiguredPaymentGatewayAdapter(providerName).issueRefund(paymentId, amountPaise, reason)
      runCatching {
        val token = "REF-${System.currentTimeMillis()}"
        val amountStr = String.format(java.util.Locale.US, "%.2f", amountPaise / 100.0)
        val hash = sha512Hex("$merchantKey|cancel_refund_transaction|$paymentId|$salt")
        val form = FormBody.Builder()
          .add("key", merchantKey)
          .add("command", "cancel_refund_transaction")
          .add("var1", paymentId)
          .add("var2", token)
          .add("var3", amountStr)
          .add("hash", hash)
          .build()
        val req = Request.Builder().url(baseUrl).post(form).build()
        httpClient.newCall(req).execute().use { resp ->
          val raw = resp.body?.string().orEmpty()
          val parsed = SimpleJsonParser.parseObject(raw)
          val ok = resp.isSuccessful && (parsed["status"] as? Number)?.toInt() == 1
          GatewayRefundResult(
            success = ok,
            refundId = if (ok) token else null,
            refundedPaise = if (ok) amountPaise else 0L,
            error = if (ok) null else "PayU refund failed: ${raw.take(120)}",
          )
        }
      }.getOrElse { ex ->
        GatewayRefundResult(false, null, 0L, ex.message)
      }
    }
}

/**
 * Paymux / SangamPay Custom Server Gateway REST Adapter.
 */
class PaymuxSangamPayGatewayAdapter(
  private val baseUrl: String,
  private val apiKey: String,
  private val httpClient: OkHttpClient = sharedHttpClient,
) : AuthorizedPaymentGatewayAdapter {
  override val providerName: String = "PAYMUX_SANGAMPAY"
  override val isLiveConfigured: Boolean = baseUrl.isNotBlank() && apiKey.isNotBlank()

  override suspend fun createAnnualOrder(
    shopId: String,
    shopName: String,
    receiptRef: String,
    preferredMethod: String,
  ): PaymentOrderInitResult = withContext(Dispatchers.IO) {
    if (!isLiveConfigured) {
      return@withContext UnconfiguredPaymentGatewayAdapter(providerName).createAnnualOrder(shopId, shopName, receiptRef, preferredMethod)
    }
    runCatching {
      val cleanBase = baseUrl.trimEnd('/')
      val body = JsonCodec.encode(
        mapOf(
          "shopId" to shopId,
          "shopName" to shopName,
          "receiptRef" to receiptRef,
          "amountPaise" to SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
          "currency" to SubscriptionPricing.CURRENCY_INR,
          "method" to preferredMethod,
        ),
      )
      val req = Request.Builder()
        .url("$cleanBase/v1/orders")
        .header("Authorization", "Bearer ${apiKey.trim()}")
        .post(body.toRequestBody(JSON_MEDIA))
        .build()
      httpClient.newCall(req).execute().use { resp ->
        val raw = resp.body?.string().orEmpty()
        val parsed = SimpleJsonParser.parseObject(raw)
        val oid = parsed["orderId"]?.toString().orEmpty()
        PaymentOrderInitResult(
          accepted = resp.isSuccessful && oid.isNotBlank(),
          providerName = providerName,
          orderId = oid,
          amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
          currency = SubscriptionPricing.CURRENCY_INR,
          upiIntentUri = parsed["upiIntentUri"]?.toString(),
          checkoutUrl = parsed["checkoutUrl"]?.toString(),
          error = if (resp.isSuccessful) null else "Paymux order failed (HTTP ${resp.code})",
        )
      }
    }.getOrElse { ex ->
      PaymentOrderInitResult(false, providerName, "", SubscriptionPricing.ANNUAL_AMOUNT_PAISE, SubscriptionPricing.CURRENCY_INR, error = ex.message)
    }
  }

  override fun verifyWebhookSignature(rawWebhookBody: String, signatureHeader: String): Boolean {
    return SignedWebhookVerifier.verifySignature(rawWebhookBody, signatureHeader, apiKey)
  }

  override suspend fun confirmPaymentOnServer(orderId: String, paymentId: String): ServerPaymentConfirmation =
    withContext(Dispatchers.IO) {
      if (!isLiveConfigured) return@withContext UnconfiguredPaymentGatewayAdapter(providerName).confirmPaymentOnServer(orderId, paymentId)
      runCatching {
        val cleanBase = baseUrl.trimEnd('/')
        val req = Request.Builder()
          .url("$cleanBase/v1/orders/$orderId/verify?paymentId=$paymentId")
          .header("Authorization", "Bearer ${apiKey.trim()}")
          .get()
          .build()
        httpClient.newCall(req).execute().use { resp ->
          val raw = resp.body?.string().orEmpty()
          val parsed = SimpleJsonParser.parseObject(raw)
          val ok = resp.isSuccessful && (parsed["verified"] as? Boolean == true)
          val amt = (parsed["capturedAmountPaise"] as? Number)?.toLong() ?: 0L
          ServerPaymentConfirmation(
            verified = ok && amt == SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
            orderId = orderId,
            paymentId = paymentId,
            capturedAmountPaise = if (ok) amt else 0L,
            currency = SubscriptionPricing.CURRENCY_INR,
            paymentMethod = parsed["paymentMethod"]?.toString() ?: "UPI",
            failureReason = if (!ok) parsed["error"]?.toString() ?: "Verification failed" else null,
          )
        }
      }.getOrElse { ex ->
        ServerPaymentConfirmation(false, orderId, paymentId, 0L, SubscriptionPricing.CURRENCY_INR, "UNKNOWN", ex.message)
      }
    }

  override suspend fun issueRefund(paymentId: String, amountPaise: Long, reason: String): GatewayRefundResult =
    withContext(Dispatchers.IO) {
      if (!isLiveConfigured) return@withContext UnconfiguredPaymentGatewayAdapter(providerName).issueRefund(paymentId, amountPaise, reason)
      runCatching {
        val cleanBase = baseUrl.trimEnd('/')
        val body = JsonCodec.encode(mapOf("paymentId" to paymentId, "amountPaise" to amountPaise, "reason" to reason))
        val req = Request.Builder()
          .url("$cleanBase/v1/refunds")
          .header("Authorization", "Bearer ${apiKey.trim()}")
          .post(body.toRequestBody(JSON_MEDIA))
          .build()
        httpClient.newCall(req).execute().use { resp ->
          val raw = resp.body?.string().orEmpty()
          val parsed = SimpleJsonParser.parseObject(raw)
          val rid = parsed["refundId"]?.toString()
          GatewayRefundResult(resp.isSuccessful && !rid.isNullOrBlank(), rid, if (resp.isSuccessful) amountPaise else 0L)
        }
      }.getOrElse { ex ->
        GatewayRefundResult(false, null, 0L, ex.message)
      }
    }
}

object PaymentGatewayFactory {
  private fun cleanSecret(raw: String): String {
    val trimmed = raw.trim()
    return if (
      trimmed.equals("UNCONFIGURED", ignoreCase = true) ||
      trimmed.startsWith("MY_", ignoreCase = true)
    ) {
      ""
    } else {
      trimmed
    }
  }

  fun fromBuildConfig(): AuthorizedPaymentGatewayAdapter {
    val rzpKeyId = cleanSecret(BuildConfig.RAZORPAY_KEY_ID)
    val rzpKeySecret = cleanSecret(BuildConfig.RAZORPAY_KEY_SECRET)
    val rzpWebhookSecret = cleanSecret(BuildConfig.RAZORPAY_WEBHOOK_SECRET)
    if (rzpKeyId.isNotBlank() && rzpKeySecret.isNotBlank() && rzpWebhookSecret.isNotBlank()) {
      return RazorpayGatewayAdapter(
        keyId = rzpKeyId,
        keySecret = rzpKeySecret,
        webhookSecret = rzpWebhookSecret,
      )
    }
    val cfAppId = cleanSecret(BuildConfig.CASHFREE_APP_ID)
    val cfSecret = cleanSecret(BuildConfig.CASHFREE_SECRET_KEY)
    val cfWebhook = cleanSecret(BuildConfig.CASHFREE_WEBHOOK_SECRET)
    if (cfAppId.isNotBlank() && cfSecret.isNotBlank() && cfWebhook.isNotBlank()) {
      return CashfreeGatewayAdapter(
        appId = cfAppId,
        secretKey = cfSecret,
        webhookSecret = cfWebhook,
      )
    }
    val payuKey = cleanSecret(BuildConfig.PAYU_MERCHANT_KEY)
    val payuSalt = cleanSecret(BuildConfig.PAYU_SALT)
    if (payuKey.isNotBlank() && payuSalt.isNotBlank()) {
      return PayUGatewayAdapter(
        merchantKey = payuKey,
        salt = payuSalt,
      )
    }
    val paymuxUrl = cleanSecret(BuildConfig.PAYMUX_BASE_URL)
    val paymuxKey = cleanSecret(BuildConfig.PAYMUX_API_KEY)
    if (paymuxUrl.isNotBlank() && paymuxKey.isNotBlank()) {
      return PaymuxSangamPayGatewayAdapter(
        baseUrl = paymuxUrl,
        apiKey = paymuxKey,
      )
    }
    return UnconfiguredPaymentGatewayAdapter()
  }
}
