package com.example.core.comms

import com.example.BuildConfig
import com.example.data.local.OtpPurpose
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SmtpConfig(
  val host: String = "",
  val port: Int = 587,
  val username: String = "",
  val password: String = "",
  val fromAddress: String = "",
  val fromName: String = "OSKHETRI Kirana OS",
  val useStartTls: Boolean = true,
  val useImplicitSsl: Boolean = false,
  val allowPlaintextLocalhostForTest: Boolean = false,
) {
  val isConfigured: Boolean
    get() = host.isNotBlank() && fromAddress.isNotBlank() && port in 1..65535

  val isLoopbackHost: Boolean
    get() = host.equals("localhost", ignoreCase = true) ||
      host == "127.0.0.1" ||
      host == "::1"

  companion object {
    private fun sanitizeSecret(raw: String): String {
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

    fun fromBuildConfig(): SmtpConfig {
      val host = sanitizeSecret(BuildConfig.SMTP_HOST)
      val port = sanitizeSecret(BuildConfig.SMTP_PORT).toIntOrNull() ?: 587
      val username = sanitizeSecret(BuildConfig.SMTP_USERNAME)
      val password = sanitizeSecret(BuildConfig.SMTP_PASSWORD)
      val from = sanitizeSecret(BuildConfig.SMTP_FROM).ifEmpty { username }
      val startTls = sanitizeSecret(BuildConfig.SMTP_USE_STARTTLS).lowercase().let {
        if (it.isEmpty()) true else it == "true" || it == "1"
      }
      return SmtpConfig(
        host = host,
        port = port,
        username = username,
        password = password,
        fromAddress = from,
        useStartTls = startTls,
        useImplicitSsl = port == 465,
      )
    }
  }
}

data class SmtpDeliveryResult(
  val delivered: Boolean,
  val configured: Boolean,
  val messageId: String? = null,
  val transportSummary: String,
  val error: String? = null,
)

interface EmailOtpTransport {
  val isConfigured: Boolean
  fun describeMode(): String
  suspend fun sendOtpEmail(
    toEmail: String,
    recipientName: String,
    otpCode: String,
    purpose: OtpPurpose,
    expiryMinutes: Int = 5,
  ): SmtpDeliveryResult
}

data class EmailTemplateContent(
  val subject: String,
  val plainTextBody: String,
  val htmlBody: String,
)

object OskhetriOtpEmailTemplates {
  fun build(
    recipientName: String,
    otpCode: String,
    purpose: OtpPurpose,
    expiryMinutes: Int = 5,
  ): EmailTemplateContent {
    val safeName = recipientName.trim().ifEmpty { "Kirana Partner" }
      .replace("<", "&lt;")
      .replace(">", "&gt;")
    val (headline, contextLine, actionNote) = when (purpose) {
      OtpPurpose.REGISTRATION -> Triple(
        "Welcome to OSKHETRI Kirana OS",
        "Complete your new store account registration using this 6-digit verification code.",
        "Enter this code in the OSKHETRI Verification screen to confirm your email address.",
      )
      OtpPurpose.EMAIL_VERIFICATION -> Triple(
        "Verify Your OSKHETRI Email Address",
        "Use the 6-digit security code below to verify your email address for store alerts and recovery.",
        "If you did not request email verification, you can safely ignore this email.",
      )
      OtpPurpose.PASSWORD_RESET -> Triple(
        "Reset Your OSKHETRI Password",
        "We received a request to reset the password on your OSKHETRI Kirana OS account.",
        "For your security, completing this reset will automatically sign out all active store sessions. Never share this code with anyone.",
      )
    }

    val subject = when (purpose) {
      OtpPurpose.REGISTRATION -> "OSKHETRI — Account Verification Code"
      OtpPurpose.EMAIL_VERIFICATION -> "OSKHETRI — Email Verification OTP"
      OtpPurpose.PASSWORD_RESET -> "OSKHETRI — Password Reset Security OTP"
    }

    val plainText = buildString {
      appendLine("OSKHETRI KIRANA OS")
      appendLine("==================")
      appendLine()
      appendLine("Namaste ${recipientName.trim().ifEmpty { "Partner" }},")
      appendLine()
      appendLine(headline)
      appendLine(contextLine)
      appendLine()
      appendLine("Your 6-digit OTP Code: $otpCode")
      appendLine("Valid for: $expiryMinutes minutes (single-use only)")
      appendLine()
      appendLine(actionNote)
      appendLine()
      appendLine("OSKHETRI Support • Built for Indian Kirana Merchants")
    }

    val html = """
      <!DOCTYPE html>
      <html lang="en">
      <head>
        <meta charset="UTF-8" />
        <meta name="viewport" content="width=device-width, initial-scale=1.0" />
        <title>$subject</title>
      </head>
      <body style="margin:0;padding:24px;background-color:#F5F7F4;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#202522;">
        <table role="presentation" cellpadding="0" cellspacing="0" width="100%" style="max-width:540px;margin:0 auto;background-color:#FFFFFF;border:1px solid #E5E8E4;border-radius:16px;overflow:hidden;">
          <tr>
            <td style="background-color:#202522;padding:20px 24px;">
              <div style="font-size:18px;font-weight:700;letter-spacing:0.06em;color:#FFFFFF;">OSKHETRI</div>
              <div style="font-size:12px;color:#CFE6D8;margin-top:4px;">Smart Kirana Store OS • Security Notification</div>
            </td>
          </tr>
          <tr>
            <td style="padding:24px;">
              <p style="margin:0 0 12px 0;font-size:15px;color:#202522;">Namaste <strong>$safeName</strong>,</p>
              <h2 style="margin:0 0 10px 0;font-size:20px;color:#202522;">$headline</h2>
              <p style="margin:0 0 18px 0;font-size:14px;line-height:1.5;color:#4C5650;">$contextLine</p>
              <div style="background-color:#F5F7F4;border:1px solid #2F9E66;border-radius:12px;padding:18px;text-align:center;margin:0 0 18px 0;">
                <div style="font-size:11px;font-weight:600;letter-spacing:0.08em;color:#2F9E66;text-transform:uppercase;margin-bottom:6px;">One-Time Security Code</div>
                <div style="font-size:32px;font-weight:700;letter-spacing:0.24em;color:#202522;font-family:monospace;">$otpCode</div>
                <div style="font-size:12px;color:#777F79;margin-top:6px;">Expires in $expiryMinutes minutes • Single-use only</div>
              </div>
              <p style="margin:0;font-size:13px;line-height:1.5;color:#777F79;">$actionNote</p>
            </td>
          </tr>
          <tr>
            <td style="background-color:#F5F7F4;padding:14px 24px;border-top:1px solid #E5E8E4;font-size:11px;color:#777F79;">
              OSKHETRI • Do not reply to this automated security email. Never share your OTP with anyone.
            </td>
          </tr>
        </table>
      </body>
      </html>
    """.trimIndent()

    return EmailTemplateContent(subject = subject, plainTextBody = plainText, htmlBody = html)
  }
}

/**
 * Pure JVM/Android RFC 5321/3207/4954 SMTP client supporting STARTTLS, Implicit SSL (465),
 * and AUTH PLAIN / AUTH LOGIN with OSKHETRI HTML + plain-text multipart MIME payloads.
 * Requires configured SMTP credentials via BuildConfig/Secrets or runtime config.
 */
class SmtpEmailService(
  private val configProvider: () -> SmtpConfig = { SmtpConfig.fromBuildConfig() },
) : EmailOtpTransport {
  override val isConfigured: Boolean
    get() = configProvider().isConfigured

  override fun describeMode(): String {
    val cfg = configProvider()
    return if (!cfg.isConfigured) {
      "SMTP_UNCONFIGURED (configure SMTP_HOST, SMTP_PORT, SMTP_USERNAME, SMTP_PASSWORD, SMTP_FROM in Secrets)"
    } else {
      val transport = when {
        cfg.useImplicitSsl -> "SMTPS"
        cfg.useStartTls -> "SMTP+STARTTLS"
        cfg.isLoopbackHost && cfg.allowPlaintextLocalhostForTest -> "SMTP-LOCAL-TEST"
        else -> "SMTP-TLS-REQUIRED"
      }
      "$transport (${cfg.host}:${cfg.port})"
    }
  }

  override suspend fun sendOtpEmail(
    toEmail: String,
    recipientName: String,
    otpCode: String,
    purpose: OtpPurpose,
    expiryMinutes: Int,
  ): SmtpDeliveryResult = withContext(Dispatchers.IO) {
    val cfg = configProvider()
    if (!cfg.isConfigured) {
      return@withContext SmtpDeliveryResult(
        delivered = false,
        configured = false,
        transportSummary = describeMode(),
        error = "SMTP server is not configured. Add SMTP_HOST, SMTP_PORT, SMTP_USERNAME, SMTP_PASSWORD, and SMTP_FROM in AI Studio Secrets.",
      )
    }

    if (!cfg.useStartTls && !cfg.useImplicitSsl && !(cfg.isLoopbackHost && cfg.allowPlaintextLocalhostForTest)) {
      return@withContext SmtpDeliveryResult(
        delivered = false,
        configured = true,
        transportSummary = describeMode(),
        error = "TLS (STARTTLS or SSL) is mandatory for SMTP delivery.",
      )
    }

    val template = OskhetriOtpEmailTemplates.build(
      recipientName = recipientName,
      otpCode = otpCode,
      purpose = purpose,
      expiryMinutes = expiryMinutes,
    )
    val messageId = "<${UUID.randomUUID()}@oskhetri.in>"
    val boundary = "=_oskhetri_${UUID.randomUUID().toString().replace("-", "")}"

    var activeSocket: Socket? = null
    try {
      val baseSocket = if (cfg.useImplicitSsl) {
        (SSLSocketFactory.getDefault().createSocket() as SSLSocket).apply {
          connect(InetSocketAddress(cfg.host, cfg.port), 10_000)
          soTimeout = 12_000
          startHandshake()
        }
      } else {
        Socket().apply {
          connect(InetSocketAddress(cfg.host, cfg.port), 10_000)
          soTimeout = 12_000
        }
      }
      activeSocket = baseSocket

      var reader = BufferedReader(InputStreamReader(BufferedInputStream(baseSocket.getInputStream()), Charsets.UTF_8))
      var writer = PrintWriter(OutputStreamWriter(BufferedOutputStream(baseSocket.getOutputStream()), Charsets.UTF_8), false)

      expectCode(reader, 220, "SMTP greeting")
      sendCommand(writer, "EHLO oskhetri.local")
      var ehloLines = expectMultilineCode(reader, 250, "EHLO")

      if (cfg.useStartTls && !cfg.useImplicitSsl) {
        val supportsStartTls = ehloLines.any { it.contains("STARTTLS", ignoreCase = true) }
        if (!supportsStartTls && !cfg.allowPlaintextLocalhostForTest) {
          throw IllegalStateException("SMTP server does not advertise STARTTLS capability.")
        }
        if (supportsStartTls) {
          sendCommand(writer, "STARTTLS")
          expectCode(reader, 220, "STARTTLS")
          val tlsSocket = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(
            baseSocket,
            cfg.host,
            cfg.port,
            true,
          ) as SSLSocket
          tlsSocket.soTimeout = 12_000
          tlsSocket.startHandshake()
          activeSocket = tlsSocket
          reader = BufferedReader(InputStreamReader(BufferedInputStream(tlsSocket.getInputStream()), Charsets.UTF_8))
          writer = PrintWriter(OutputStreamWriter(BufferedOutputStream(tlsSocket.getOutputStream()), Charsets.UTF_8), false)
          sendCommand(writer, "EHLO oskhetri.local")
          ehloLines = expectMultilineCode(reader, 250, "EHLO post-STARTTLS")
        }
      }

      if (cfg.username.isNotBlank() && cfg.password.isNotBlank()) {
        val authCaps = ehloLines.joinToString(" ").uppercase()
        if (authCaps.contains("LOGIN")) {
          sendCommand(writer, "AUTH LOGIN")
          expectCode(reader, 334, "AUTH LOGIN user prompt")
          sendCommand(writer, Base64.getEncoder().encodeToString(cfg.username.toByteArray(Charsets.UTF_8)))
          expectCode(reader, 334, "AUTH LOGIN password prompt")
          sendCommand(writer, Base64.getEncoder().encodeToString(cfg.password.toByteArray(Charsets.UTF_8)))
          expectCode(reader, 235, "SMTP authentication")
        } else {
          val plainBytes = ("\u0000${cfg.username}\u0000${cfg.password}").toByteArray(Charsets.UTF_8)
          val token = Base64.getEncoder().encodeToString(plainBytes)
          sendCommand(writer, "AUTH PLAIN $token")
          expectCode(reader, 235, "SMTP AUTH PLAIN")
        }
      }

      sendCommand(writer, "MAIL FROM:<${cfg.fromAddress}>")
      expectCode(reader, 250, "MAIL FROM")

      sendCommand(writer, "RCPT TO:<$toEmail>")
      expectCode(reader, 250, "RCPT TO")

      sendCommand(writer, "DATA")
      expectCode(reader, 354, "DATA")

      val mimePayload = buildMimeMessage(
        fromName = cfg.fromName,
        fromAddress = cfg.fromAddress,
        toEmail = toEmail,
        subject = template.subject,
        messageId = messageId,
        boundary = boundary,
        plainText = template.plainTextBody,
        html = template.htmlBody,
      )
      writer.print(mimePayload)
      writer.print("\r\n.\r\n")
      writer.flush()
      expectCode(reader, 250, "SMTP DATA commit")

      runCatching {
        sendCommand(writer, "QUIT")
        expectCode(reader, 221, "QUIT")
      }

      SmtpDeliveryResult(
        delivered = true,
        configured = true,
        messageId = messageId,
        transportSummary = describeMode(),
      )
    } catch (e: Exception) {
      SmtpDeliveryResult(
        delivered = false,
        configured = true,
        transportSummary = describeMode(),
        error = "SMTP delivery failed: ${e.message ?: "connection error"}",
      )
    } finally {
      runCatching { activeSocket?.close() }
    }
  }

  private fun buildMimeMessage(
    fromName: String,
    fromAddress: String,
    toEmail: String,
    subject: String,
    messageId: String,
    boundary: String,
    plainText: String,
    html: String,
  ): String {
    fun escapeLeadingDot(raw: String): String {
      return raw.replace("\r\n", "\n")
        .replace("\n", "\r\n")
        .split("\r\n")
        .joinToString("\r\n") { line -> if (line.startsWith(".")) ".$line" else line }
    }
    return buildString {
      append("From: $fromName <$fromAddress>\r\n")
      append("To: <$toEmail>\r\n")
      append("Subject: $subject\r\n")
      append("Message-ID: $messageId\r\n")
      append("MIME-Version: 1.0\r\n")
      append("Content-Type: multipart/alternative; boundary=\"$boundary\"\r\n")
      append("\r\n")
      append("--$boundary\r\n")
      append("Content-Type: text/plain; charset=UTF-8\r\n")
      append("Content-Transfer-Encoding: 8bit\r\n\r\n")
      append(escapeLeadingDot(plainText))
      append("\r\n\r\n")
      append("--$boundary\r\n")
      append("Content-Type: text/html; charset=UTF-8\r\n")
      append("Content-Transfer-Encoding: 8bit\r\n\r\n")
      append(escapeLeadingDot(html))
      append("\r\n\r\n")
      append("--$boundary--\r\n")
    }
  }

  private fun sendCommand(writer: PrintWriter, cmd: String) {
    writer.print("$cmd\r\n")
    writer.flush()
  }

  private fun expectCode(reader: BufferedReader, expectedCode: Int, stage: String): List<String> {
    val lines = expectMultilineCode(reader, expectedCode, stage)
    return lines
  }

  private fun expectMultilineCode(reader: BufferedReader, expectedCode: Int, stage: String): List<String> {
    val lines = mutableListOf<String>()
    while (true) {
      val line = reader.readLine()
        ?: throw IllegalStateException("Unexpected EOF during $stage")
      lines += line
      if (line.length >= 3) {
        val code = line.substring(0, 3).toIntOrNull()
        val separator = if (line.length > 3) line[3] else ' '
        if (separator != '-') {
          if (code != expectedCode) {
            throw IllegalStateException("$stage rejected with SMTP $line")
          }
          break
        }
      } else {
        break
      }
    }
    return lines
  }
}
