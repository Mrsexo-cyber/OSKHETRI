package com.example.core.security

import com.example.core.comms.EmailOtpTransport
import com.example.core.comms.SmtpDeliveryResult
import com.example.data.local.OskhetriPart5Dao
import com.example.data.local.OtpPurpose
import com.example.data.local.OtpRateLimitEntity
import com.example.data.local.OtpTokenEntity
import java.security.MessageDigest
import java.security.SecureRandom

data class OtpDispatchResult(
  val purpose: OtpPurpose,
  val delivered: Boolean,
  val smtpConfigured: Boolean,
  val transportSummary: String,
  val publicMessage: String,
  val cooldownSecondsRemaining: Int = 0,
)

/**
 * Cryptographic Email OTP Security Manager:
 * - CSPRNG 6-digit OTP generation via SecureRandom
 * - Salted SHA-256 OTP hash (plaintext OTP is NEVER stored, logged, or returned to UI)
 * - Separate purpose scoping (REGISTRATION, EMAIL_VERIFICATION, PASSWORD_RESET)
 * - 5-minute TTL, single-use enforcement, resend invalidation of prior unused tokens
 * - 60s resend cooldown, 5 max verification attempts, and per-email + per-device rate limiting
 */
class OtpSecurityManager(
  private val part5Dao: OskhetriPart5Dao,
  private val transport: EmailOtpTransport,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  companion object {
    const val OTP_TTL_MS: Long = 5L * 60L * 1000L // 5 minutes
    const val RESEND_COOLDOWN_MS: Long = 60L * 1000L // 60 seconds
    const val RATE_WINDOW_MS: Long = 15L * 60L * 1000L // 15 minutes
    const val MAX_EMAIL_REQUESTS_PER_WINDOW = 5
    const val MAX_DEVICE_REQUESTS_PER_WINDOW = 12
    const val MAX_VERIFY_ATTEMPTS = 5
  }

  private val random = SecureRandom()

  fun isSmtpConfigured(): Boolean = transport.isConfigured

  fun describeTransport(): String = transport.describeMode()

  suspend fun issueAndDispatchOtp(
    email: String,
    userId: String?,
    recipientName: String,
    purpose: OtpPurpose,
    deviceOrIp: String,
    accountExists: Boolean = true,
  ): Result<OtpDispatchResult> = runCatching {
    val cleanEmail = email.trim().lowercase()
    val now = clock()
    val cleanDevice = deviceOrIp.trim().ifEmpty { "local-device" }

    // Enforce device rate limit first
    checkAndIncrementRateLimit(
      bucketKey = "DEV:$cleanDevice",
      maxPerWindow = MAX_DEVICE_REQUESTS_PER_WINDOW,
      enforceCooldown = false,
      now = now,
    )

    // Enforce per-email + purpose rate limit & resend cooldown (share bucket across signup & verification resend)
    val rateScope = if (purpose == OtpPurpose.REGISTRATION || purpose == OtpPurpose.EMAIL_VERIFICATION) {
      "EMAIL_VERIFY"
    } else {
      purpose.name
    }
    checkAndIncrementRateLimit(
      bucketKey = "EMAIL:$rateScope:$cleanEmail",
      maxPerWindow = MAX_EMAIL_REQUESTS_PER_WINDOW,
      enforceCooldown = true,
      now = now,
    )

    if (!accountExists) {
      // Anti-enumeration constant work path: perform dummy hash & return generic notice
      val dummySalt = generateSaltHex()
      hashOtp(dummySalt, purpose, cleanEmail, "000000")
      return@runCatching OtpDispatchResult(
        purpose = purpose,
        delivered = false,
        smtpConfigured = transport.isConfigured,
        transportSummary = transport.describeMode(),
        publicMessage = "If an account exists for $cleanEmail, a 6-digit OTP has been sent (valid 5 minutes).",
        cooldownSecondsRemaining = (RESEND_COOLDOWN_MS / 1000L).toInt(),
      )
    }

    // Invalidate all prior active unused OTPs for this email & purpose (resend invalidation)
    part5Dao.invalidateActiveOtps(cleanEmail, purpose.name)

    val rawOtp = TokenGenerator.newNumericCode(6)
    val saltHex = generateSaltHex()
    val otpHash = hashOtp(saltHex, purpose, cleanEmail, rawOtp)

    val delivery: SmtpDeliveryResult = transport.sendOtpEmail(
      toEmail = cleanEmail,
      recipientName = recipientName,
      otpCode = rawOtp,
      purpose = purpose,
      expiryMinutes = 5,
    )

    val tokenEntity = OtpTokenEntity(
      id = IdGenerator.newUuid(),
      email = cleanEmail,
      userId = userId,
      purpose = purpose.name,
      otpHash = otpHash,
      saltHex = saltHex,
      attempts = 0,
      maxAttempts = MAX_VERIFY_ATTEMPTS,
      isUsed = false,
      isInvalidated = !delivery.delivered, // Do not leave usable dangling OTP if SMTP did not deliver
      expiresAt = now + OTP_TTL_MS,
      createdAt = now,
      usedAt = null,
      deliveryStatus = when {
        delivery.delivered -> "SENT"
        !delivery.configured -> "FAILED_UNCONFIGURED"
        else -> "FAILED_TRANSPORT"
      },
      requestIpOrDevice = cleanDevice,
    )
    part5Dao.insertOtpToken(tokenEntity)

    val publicMsg = when {
      delivery.delivered && purpose == OtpPurpose.PASSWORD_RESET ->
        "If an account exists for $cleanEmail, a 6-digit reset OTP has been sent (valid for 5 minutes)."
      delivery.delivered ->
        "A 6-digit verification OTP has been sent to $cleanEmail (valid for 5 minutes)."
      !delivery.configured && purpose == OtpPurpose.PASSWORD_RESET ->
        "SMTP email service is not configured yet. Configure SMTP Secrets before sending password reset OTP emails."
      !delivery.configured ->
        "Account created, but verification email could not be sent because SMTP is not configured."
      else ->
        delivery.error ?: "Unable to deliver OTP email right now. Please check SMTP configuration."
    }

    OtpDispatchResult(
      purpose = purpose,
      delivered = delivery.delivered,
      smtpConfigured = delivery.configured,
      transportSummary = delivery.transportSummary,
      publicMessage = publicMsg,
      cooldownSecondsRemaining = (RESEND_COOLDOWN_MS / 1000L).toInt(),
    )
  }

  suspend fun verifyOtp(
    email: String,
    enteredCode: String,
    purpose: OtpPurpose,
  ): Result<OtpTokenEntity> = runCatching {
    val cleanEmail = email.trim().lowercase()
    val cleanCode = enteredCode.trim()
    require(cleanCode.length == 6 && cleanCode.all { it.isDigit() }) {
      "Enter a valid 6-digit numeric OTP."
    }

    val now = clock()
    val token = part5Dao.findLatestActiveOtp(cleanEmail, purpose.name)
      ?: throw IllegalArgumentException("Invalid or expired verification code.")

    if (token.isUsed || token.isInvalidated) {
      throw IllegalArgumentException("This OTP has already been used or superseded. Request a new OTP.")
    }
    if (now > token.expiresAt) {
      part5Dao.updateOtpToken(token.copy(isInvalidated = true))
      throw IllegalArgumentException("OTP expired after 5 minutes. Request a new code.")
    }
    if (token.attempts >= token.maxAttempts) {
      part5Dao.updateOtpToken(token.copy(isInvalidated = true))
      throw IllegalStateException("Too many incorrect OTP attempts. Request a new OTP.")
    }

    val expectedBytes = token.otpHash.toByteArray(Charsets.UTF_8)
    val actualBytes = hashOtp(token.saltHex, purpose, cleanEmail, cleanCode).toByteArray(Charsets.UTF_8)
    val matches = expectedBytes.size == actualBytes.size && MessageDigest.isEqual(expectedBytes, actualBytes)

    if (!matches) {
      val nextAttempts = token.attempts + 1
      val lockedOut = nextAttempts >= token.maxAttempts
      part5Dao.updateOtpToken(
        token.copy(
          attempts = nextAttempts,
          isInvalidated = lockedOut,
        ),
      )
      val remaining = (token.maxAttempts - nextAttempts).coerceAtLeast(0)
      throw IllegalArgumentException(
        if (lockedOut) "Too many failed attempts. OTP locked — request a new OTP."
        else "Incorrect OTP code ($remaining attempt(s) remaining).",
      )
    }

    val consumed = token.copy(
      isUsed = true,
      usedAt = now,
      attempts = token.attempts + 1,
    )
    part5Dao.updateOtpToken(consumed)
    consumed
  }

  private suspend fun checkAndIncrementRateLimit(
    bucketKey: String,
    maxPerWindow: Int,
    enforceCooldown: Boolean,
    now: Long,
  ) {
    val existing = part5Dao.findRateLimit(bucketKey)
    if (existing != null) {
      existing.lockedUntil?.let { until ->
        if (now < until) {
          val waitSec = ((until - now) / 1000L).coerceAtLeast(1L)
          throw IllegalStateException("Too many OTP requests. Please wait ${waitSec}s before retrying.")
        }
      }
      if (enforceCooldown && now - existing.lastSentAt < RESEND_COOLDOWN_MS) {
        val waitSec = ((RESEND_COOLDOWN_MS - (now - existing.lastSentAt)) / 1000L).coerceAtLeast(1L)
        throw IllegalStateException("Please wait ${waitSec}s before requesting another OTP.")
      }
      val withinWindow = now - existing.windowStartAt < RATE_WINDOW_MS
      val nextCount = if (withinWindow) existing.requestCount + 1 else 1
      val windowStart = if (withinWindow) existing.windowStartAt else now
      if (nextCount > maxPerWindow) {
        val lockUntil = now + RATE_WINDOW_MS
        part5Dao.upsertRateLimit(
          existing.copy(
            windowStartAt = windowStart,
            requestCount = nextCount,
            lockedUntil = lockUntil,
          ),
        )
        throw IllegalStateException("OTP rate limit reached for this window. Try again after 15 minutes.")
      }
      part5Dao.upsertRateLimit(
        OtpRateLimitEntity(
          bucketKey = bucketKey,
          windowStartAt = windowStart,
          requestCount = nextCount,
          lastSentAt = now,
          lockedUntil = null,
        ),
      )
    } else {
      part5Dao.upsertRateLimit(
        OtpRateLimitEntity(
          bucketKey = bucketKey,
          windowStartAt = now,
          requestCount = 1,
          lastSentAt = now,
          lockedUntil = null,
        ),
      )
    }
  }

  private fun generateSaltHex(): String {
    val bytes = ByteArray(16)
    random.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
  }

  private fun hashOtp(
    saltHex: String,
    purpose: OtpPurpose,
    email: String,
    code: String,
  ): String = TokenGenerator.sha256("$saltHex:${purpose.name}:$email:$code")
}
