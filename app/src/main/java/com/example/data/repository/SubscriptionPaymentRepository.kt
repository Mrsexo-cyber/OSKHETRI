package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.payments.AuthorizedPaymentGatewayAdapter
import com.example.core.payments.SubscriptionPricing
import com.example.core.security.IdGenerator
import com.example.core.security.TenantAuthorizationGuard
import com.example.data.local.AuditEventEntity
import com.example.data.local.LedgerEntryKind
import com.example.data.local.OskhetriDatabase
import com.example.data.local.OskhetriPart5Dao
import com.example.data.local.Part4NetworkGovernanceDao
import com.example.data.local.PaymentLedgerBook
import com.example.data.local.PaymentLedgerEntryEntity
import com.example.data.local.PaymentLifecycleStatus
import com.example.data.local.PermissionKey
import com.example.data.local.RbacShopDao
import com.example.data.local.ShopEntity
import com.example.data.local.SubscriptionPaymentEntity
import com.example.data.local.SubscriptionPaymentStatus
import com.example.data.local.SubscriptionPlan
import com.example.data.local.SubscriptionRecordEntity
import com.example.data.local.SubscriptionStatus
import com.example.data.local.TenantOperationsDao
import kotlinx.coroutines.flow.Flow

class SubscriptionReadOnlyException(message: String) : IllegalStateException(message)

data class SubscriptionEvaluation(
  val effectiveStatus: SubscriptionStatus,
  val isReadOnlyMode: Boolean,
  val isTrial: Boolean,
  val daysElapsedInTrial: Int,
  val daysRemaining: Int,
  val dueReminderMilestoneDay: Int?,
  val autoRenew: Boolean,
  val expiresAtMillis: Long,
)

class SubscriptionPaymentRepository(
  private val part4Dao: Part4NetworkGovernanceDao,
  private val rbacDao: RbacShopDao,
  private val tenantDao: TenantOperationsDao,
  private val part5Dao: OskhetriPart5Dao,
  private val guard: TenantAuthorizationGuard,
  private val gatewayAdapter: AuthorizedPaymentGatewayAdapter,
  private val db: OskhetriDatabase? = null,
) {
  companion object {
    const val DAY_MS: Long = 86_400_000L

    fun evaluate(
      record: SubscriptionRecordEntity?,
      nowMillis: Long = System.currentTimeMillis(),
    ): SubscriptionEvaluation {
      if (record == null) {
        return SubscriptionEvaluation(
          effectiveStatus = SubscriptionStatus.TRIALING,
          isReadOnlyMode = false,
          isTrial = true,
          daysElapsedInTrial = 0,
          daysRemaining = 30,
          dueReminderMilestoneDay = null,
          autoRenew = false,
          expiresAtMillis = nowMillis + 30L * DAY_MS,
        )
      }

      val isActiveAnnual = record.status == SubscriptionStatus.ACTIVE.name &&
        (record.plan == SubscriptionPlan.ANNUAL_299.name || record.plan == SubscriptionPlan.KIRANA_PRO.name || record.plan == SubscriptionPlan.ENTERPRISE.name)

      if (isActiveAnnual) {
        val expired = nowMillis > record.currentPeriodEnd
        val remDays = ((record.currentPeriodEnd - nowMillis).coerceAtLeast(0L) / DAY_MS).toInt()
        return SubscriptionEvaluation(
          effectiveStatus = if (expired) SubscriptionStatus.EXPIRED_READ_ONLY else SubscriptionStatus.ACTIVE,
          isReadOnlyMode = expired,
          isTrial = false,
          daysElapsedInTrial = 30,
          daysRemaining = remDays,
          dueReminderMilestoneDay = null,
          autoRenew = false,
          expiresAtMillis = record.currentPeriodEnd,
        )
      }

      if (record.status == SubscriptionStatus.EXPIRED_READ_ONLY.name ||
        record.status == SubscriptionStatus.PAST_DUE.name ||
        record.status == SubscriptionStatus.CANCELLED.name
      ) {
        return SubscriptionEvaluation(
          effectiveStatus = SubscriptionStatus.EXPIRED_READ_ONLY,
          isReadOnlyMode = true,
          isTrial = false,
          daysElapsedInTrial = 30,
          daysRemaining = 0,
          dueReminderMilestoneDay = 30,
          autoRenew = false,
          expiresAtMillis = record.currentPeriodEnd,
        )
      }

      val trialEnd = if (record.trialEndsAt > 0L) record.trialEndsAt else record.currentPeriodEnd
      val trialStart = if (record.trialStartedAt > 0L) record.trialStartedAt else (trialEnd - SubscriptionPricing.TRIAL_DAYS * DAY_MS)
      val elapsed = ((nowMillis - trialStart).coerceAtLeast(0L) / DAY_MS).toInt()
      val remaining = (((trialEnd - nowMillis).coerceAtLeast(0L) + DAY_MS - 1L) / DAY_MS).toInt()
      val expired = nowMillis > trialEnd

      val dueReminder = SubscriptionPricing.REMINDER_MILESTONE_DAYS
        .filter { milestone -> elapsed >= milestone && milestone > record.lastReminderDay }
        .maxOrNull()

      return SubscriptionEvaluation(
        effectiveStatus = if (expired) SubscriptionStatus.EXPIRED_READ_ONLY else SubscriptionStatus.TRIALING,
        isReadOnlyMode = expired,
        isTrial = !expired,
        daysElapsedInTrial = elapsed.coerceAtMost(30),
        daysRemaining = if (expired) 0 else remaining,
        dueReminderMilestoneDay = dueReminder,
        autoRenew = false,
        expiresAtMillis = trialEnd,
      )
    }
  }

  private suspend fun <T> runAtomic(block: suspend () -> T): T {
    return db?.withTransaction { block() } ?: block()
  }

  fun observePayments(shopId: String): Flow<List<SubscriptionPaymentEntity>> = part4Dao.observePaymentsForShop(shopId)

  fun observeSubscriptionLedger(shopId: String): Flow<List<PaymentLedgerEntryEntity>> =
    part5Dao.observePaymentLedgerEntries(shopId)

  fun isGatewayConfigured(): Boolean = gatewayAdapter.isLiveConfigured

  fun configuredGatewayName(): String = gatewayAdapter.providerName

  suspend fun syncTrialExpiryAndReminders(
    shopId: String,
    nowMillis: Long = System.currentTimeMillis(),
  ): SubscriptionEvaluation {
    val record = rbacDao.getSubscription(shopId)
    val eval = evaluate(record, nowMillis)
    if (record != null && eval.isReadOnlyMode && record.status != SubscriptionStatus.EXPIRED_READ_ONLY.name) {
      rbacDao.insertSubscription(
        record.copy(
          status = SubscriptionStatus.EXPIRED_READ_ONLY.name,
          readOnlySince = record.readOnlySince ?: nowMillis,
          autoRenew = false,
          updatedAt = nowMillis,
        ),
      )
    }
    return eval
  }

  suspend fun acknowledgeReminderDay(
    actorUserId: String,
    shopId: String,
    day: Int,
  ): Result<SubscriptionRecordEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.SUBSCRIPTION_MANAGE)
    val existing = rbacDao.getSubscription(shopId) ?: throw IllegalStateException("Subscription record not found.")
    val updated = existing.copy(
      lastReminderDay = maxOf(existing.lastReminderDay, day),
      updatedAt = System.currentTimeMillis(),
    )
    rbacDao.insertSubscription(updated)
    updated
  }

  suspend fun assertWritableSubscription(
    shopId: String,
    nowMillis: Long = System.currentTimeMillis(),
  ) {
    val eval = syncTrialExpiryAndReminders(shopId, nowMillis)
    if (eval.isReadOnlyMode) {
      throw SubscriptionReadOnlyException(
        "Subscription expired — store is in Read-Only mode. Export backups anytime or reactivate for ₹299/year.",
      )
    }
  }

  /**
   * Starts a ₹299/year (365-day, no auto-pay) checkout order through the configured Payment Gateway Adapter.
   * Never activates the subscription at checkout initiation.
   */
  suspend fun initiateAnnualCheckout(
    actorUserId: String,
    shopId: String,
    preferredMethod: String = "UPI",
  ): Result<Pair<SubscriptionPaymentEntity, String?>> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.SUBSCRIPTION_MANAGE)
    val shop = rbacDao.findShopById(shopId) ?: throw IllegalStateException("Store not found.")
    val receiptRef = IdGenerator.newReferenceNumber("SUB299")
    val init = gatewayAdapter.createAnnualOrder(
      shopId = shopId,
      shopName = shop.name,
      receiptRef = receiptRef,
      preferredMethod = preferredMethod,
    )
    if (!init.accepted || init.orderId.isBlank()) {
      throw IllegalStateException(init.error ?: "Payment gateway could not create ₹299 order.")
    }
    require(init.amountPaise == SubscriptionPricing.ANNUAL_AMOUNT_PAISE && init.currency == SubscriptionPricing.CURRENCY_INR) {
      "Order amount tampering rejected: expected ₹299 INR."
    }

    val now = System.currentTimeMillis()
    val payment = SubscriptionPaymentEntity(
      id = IdGenerator.newUuid(),
      shopId = shopId,
      actorUserId = actorUserId,
      orderId = init.orderId,
      providerName = init.providerName,
      paymentMethod = preferredMethod.uppercase(),
      amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
      currency = SubscriptionPricing.CURRENCY_INR,
      status = SubscriptionPaymentStatus.PENDING_WEBHOOK.name,
      createdAt = now,
      updatedAt = now,
    )
    runAtomic {
      part4Dao.upsertPayment(payment)
      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.OSKHETRI_SUBSCRIPTION.name,
          entryKind = LedgerEntryKind.CHARGE.name,
          referenceId = payment.id,
          referenceNumber = payment.orderId,
          tenderType = preferredMethod.uppercase(),
          amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
          status = PaymentLifecycleStatus.CHECKOUT_INITIATED.name,
          vpaOrAccount = init.providerName,
          idempotencyKey = "sub_init_${payment.orderId}",
          notes = "OSKHETRI Annual (₹299/yr) checkout initiated — awaiting verified webhook",
          actorUserId = actorUserId,
          createdAt = now,
        ),
      )
      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "SUBSCRIPTION_ORDER_CREATED",
          entityType = "subscription_payment",
          entityId = payment.id,
          summary = "Initiated ₹299 annual checkout order ${payment.orderId} via ${payment.paymentMethod}",
          createdAt = now,
        ),
      )
    }
    payment to (init.upiIntentUri ?: init.checkoutUrl)
  }

  /**
   * Security safeguard: explicitly rejects client-supplied payment screenshots or unverified
   * client-side success responses. Never activates a subscription without signed webhook + server check.
   */
  suspend fun rejectUnverifiedClientPaymentClaim(
    actorUserId: String,
    shopId: String,
    orderId: String,
    claimSource: String,
  ): Result<SubscriptionPaymentEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.SUBSCRIPTION_MANAGE)
    val existing = part4Dao.findPaymentByOrderId(orderId)
    val now = System.currentTimeMillis()
    val rejected = (existing ?: SubscriptionPaymentEntity(
      id = IdGenerator.newUuid(),
      shopId = shopId,
      actorUserId = actorUserId,
      orderId = orderId.ifBlank { "UNVERIFIED-${IdGenerator.newUuid().take(8)}" },
      providerName = gatewayAdapter.providerName,
      amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
      createdAt = now,
      updatedAt = now,
    )).copy(
      status = SubscriptionPaymentStatus.CLIENT_UNVERIFIED_REJECTED.name,
      webhookSignatureVerified = false,
      failureReason = "Blocked unverified activation attempt ($claimSource). Signed webhook + server confirmation required.",
      updatedAt = now,
    )
    runAtomic {
      part4Dao.upsertPayment(rejected)
      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.OSKHETRI_SUBSCRIPTION.name,
          entryKind = LedgerEntryKind.REVERSAL.name,
          referenceId = rejected.id,
          referenceNumber = rejected.orderId,
          tenderType = rejected.paymentMethod,
          amountPaise = rejected.amountPaise,
          status = PaymentLifecycleStatus.PAYMENT_FAILED.name,
          vpaOrAccount = rejected.providerName,
          idempotencyKey = "sub_reject_${rejected.id}_$now",
          notes = "Blocked unverified client claim ($claimSource)",
          actorUserId = actorUserId,
          createdAt = now,
        ),
      )
      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "UNVERIFIED_PAYMENT_REJECTED",
          entityType = "subscription_payment",
          entityId = rejected.id,
          summary = "Rejected unverified payment activation claim ($claimSource) for ${rejected.orderId}",
          createdAt = now,
        ),
      )
    }
    rejected
  }

  /**
   * Verifies BOTH cryptographic webhook signature AND authoritative server-side order confirmation
   * before activating the 365-day ₹299 annual subscription.
   */
  suspend fun verifyWebhookAndActivate(
    actorUserId: String,
    shopId: String,
    orderId: String,
    paymentId: String,
    webhookEventId: String,
    rawWebhookBody: String,
    signatureHeader: String,
    nowMillis: Long = System.currentTimeMillis(),
  ): Result<SubscriptionRecordEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.SUBSCRIPTION_MANAGE)
    require(webhookEventId.isNotBlank()) { "Webhook event ID is required." }

    part4Dao.findPaymentByWebhookEventId(webhookEventId)?.let { already ->
      if (already.status == SubscriptionPaymentStatus.VERIFIED_CAPTURED.name) {
        return@runCatching rbacDao.getSubscription(shopId)
          ?: throw IllegalStateException("Subscription missing for verified event.")
      }
    }

    if (!gatewayAdapter.verifyWebhookSignature(rawWebhookBody, signatureHeader)) {
      part4Dao.findPaymentByOrderId(orderId)?.let { existing ->
        part4Dao.upsertPayment(
          existing.copy(
            status = SubscriptionPaymentStatus.FAILED.name,
            webhookSignatureVerified = false,
            failureReason = "Invalid webhook HMAC signature.",
            updatedAt = nowMillis,
          ),
        )
      }
      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "WEBHOOK_SIGNATURE_INVALID",
          entityType = "subscription_payment",
          entityId = orderId,
          summary = "Blocked activation for $orderId: invalid webhook signature",
          createdAt = nowMillis,
        ),
      )
      throw SecurityException("Webhook signature verification failed. Activation blocked.")
    }

    val serverCheck = gatewayAdapter.confirmPaymentOnServer(orderId, paymentId)
    if (!serverCheck.verified ||
      serverCheck.capturedAmountPaise != SubscriptionPricing.ANNUAL_AMOUNT_PAISE ||
      serverCheck.currency != SubscriptionPricing.CURRENCY_INR
    ) {
      throw SecurityException(
        serverCheck.failureReason ?: "Server-side payment confirmation failed or amount != ₹299 INR.",
      )
    }

    val existingPay = part4Dao.findPaymentByOrderId(orderId)
      ?: throw IllegalArgumentException("Payment order $orderId not found for store.")
    require(existingPay.shopId == shopId) { "Order $orderId belongs to a different store." }

    val receiptNumber = existingPay.receiptNumber.ifBlank { IdGenerator.newReferenceNumber("OSK299") }
    val prevSub = rbacDao.getSubscription(shopId)
    val baseEnd = if (prevSub != null && prevSub.status == SubscriptionStatus.ACTIVE.name && prevSub.currentPeriodEnd > nowMillis) {
      prevSub.currentPeriodEnd
    } else {
      nowMillis
    }
    val newPeriodEnd = baseEnd + SubscriptionPricing.ANNUAL_VALIDITY_DAYS * DAY_MS
    val activated = SubscriptionRecordEntity(
      id = prevSub?.id ?: IdGenerator.newUuid(),
      shopId = shopId,
      plan = SubscriptionPlan.ANNUAL_299.name,
      status = SubscriptionStatus.ACTIVE.name,
      billingCycle = "ANNUAL",
      amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
      trialStartedAt = prevSub?.trialStartedAt ?: nowMillis,
      trialEndsAt = prevSub?.trialEndsAt ?: nowMillis,
      lastReminderDay = 30,
      activatedAt = nowMillis,
      autoRenew = false,
      readOnlySince = null,
      currentPeriodEnd = newPeriodEnd,
      updatedAt = nowMillis,
    )

    runAtomic {
      part4Dao.upsertPayment(
        existingPay.copy(
          paymentId = serverCheck.paymentId ?: paymentId,
          paymentMethod = serverCheck.paymentMethod,
          status = SubscriptionPaymentStatus.VERIFIED_CAPTURED.name,
          receiptNumber = receiptNumber,
          webhookSignatureVerified = true,
          webhookEventId = webhookEventId,
          reconciled = true,
          failureReason = "",
          updatedAt = nowMillis,
        ),
      )
      rbacDao.insertSubscription(activated)
      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.OSKHETRI_SUBSCRIPTION.name,
          entryKind = LedgerEntryKind.COLLECTION.name,
          referenceId = existingPay.id,
          referenceNumber = receiptNumber,
          tenderType = serverCheck.paymentMethod,
          amountPaise = SubscriptionPricing.ANNUAL_AMOUNT_PAISE,
          status = PaymentLifecycleStatus.PAYMENT_CONFIRMED.name,
          vpaOrAccount = existingPay.providerName,
          idempotencyKey = "sub_verify_$webhookEventId",
          notes = "Verified PG capture for $orderId (365-day ₹299 plan, no auto-pay)",
          actorUserId = actorUserId,
          createdAt = nowMillis,
        ),
      )
      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "SUBSCRIPTION_ACTIVATED_VERIFIED",
          entityType = "subscription_record",
          entityId = activated.id,
          summary = "Activated 365-day ₹299 annual plan via verified PG order $orderId (Receipt $receiptNumber)",
          createdAt = nowMillis,
        ),
      )
    }
    activated
  }

  suspend fun recordRefund(
    actorUserId: String,
    shopId: String,
    orderId: String,
    reason: String,
    nowMillis: Long = System.currentTimeMillis(),
  ): Result<SubscriptionPaymentEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.SUBSCRIPTION_MANAGE)
    val existing = part4Dao.findPaymentByOrderId(orderId) ?: throw IllegalArgumentException("Payment record not found.")
    require(existing.shopId == shopId) { "Payment belongs to another store." }
    require(existing.status == SubscriptionPaymentStatus.VERIFIED_CAPTURED.name) {
      "Only verified captured payments can be refunded."
    }
    val payId = existing.paymentId ?: throw IllegalStateException("Missing provider payment ID.")
    val refundRes = gatewayAdapter.issueRefund(payId, existing.amountPaise, reason)
    if (!refundRes.success || refundRes.refundId.isNullOrBlank()) {
      throw IllegalStateException(refundRes.error ?: "Gateway refund failed.")
    }

    val updatedPayment = existing.copy(
      status = SubscriptionPaymentStatus.REFUNDED.name,
      refundId = refundRes.refundId,
      refundAmountPaise = refundRes.refundedPaise,
      refundReason = reason.trim().ifEmpty { "Merchant requested refund" },
      reconciled = true,
      updatedAt = nowMillis,
    )
    runAtomic {
      part4Dao.upsertPayment(updatedPayment)
      rbacDao.getSubscription(shopId)?.let { sub ->
        rbacDao.insertSubscription(
          sub.copy(
            status = SubscriptionStatus.EXPIRED_READ_ONLY.name,
            readOnlySince = nowMillis,
            autoRenew = false,
            updatedAt = nowMillis,
          ),
        )
      }
      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.OSKHETRI_SUBSCRIPTION.name,
          entryKind = LedgerEntryKind.REFUND.name,
          referenceId = updatedPayment.id,
          referenceNumber = updatedPayment.receiptNumber.ifBlank { updatedPayment.orderId },
          tenderType = updatedPayment.paymentMethod,
          amountPaise = refundRes.refundedPaise,
          status = PaymentLifecycleStatus.REFUNDED.name,
          vpaOrAccount = updatedPayment.providerName,
          idempotencyKey = "sub_refund_${updatedPayment.id}_$nowMillis",
          notes = "Refund ${refundRes.refundId}: ${updatedPayment.refundReason}",
          actorUserId = actorUserId,
          createdAt = nowMillis,
        ),
      )
      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "SUBSCRIPTION_REFUNDED",
          entityType = "subscription_payment",
          entityId = updatedPayment.id,
          summary = "Refunded ₹${refundRes.refundedPaise / 100.0} (${refundRes.refundId}); store moved to read-only",
          createdAt = nowMillis,
        ),
      )
    }
    updatedPayment
  }

  suspend fun reconcilePayment(
    actorUserId: String,
    shopId: String,
    orderId: String,
  ): Result<SubscriptionPaymentEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.SUBSCRIPTION_MANAGE)
    val existing = part4Dao.findPaymentByOrderId(orderId) ?: throw IllegalArgumentException("Order not found.")
    val payId = existing.paymentId ?: throw IllegalStateException("No payment ID yet — awaiting webhook.")
    val check = gatewayAdapter.confirmPaymentOnServer(existing.orderId, payId)
    val reconciled = existing.copy(
      reconciled = check.verified && check.capturedAmountPaise == existing.amountPaise,
      updatedAt = System.currentTimeMillis(),
    )
    part4Dao.upsertPayment(reconciled)
    reconciled
  }

  fun formatPaymentReceipt(shop: ShopEntity?, payment: SubscriptionPaymentEntity): String {
    return buildString {
      appendLine("OSKHETRI SUBSCRIPTION TAX RECEIPT")
      appendLine("Receipt No: ${payment.receiptNumber.ifBlank { "PENDING" }}")
      appendLine("Store: ${shop?.name ?: "--"} (${shop?.shopCode ?: "--"})")
      appendLine("Order ID: ${payment.orderId}")
      appendLine("Payment ID: ${payment.paymentId ?: "--"}")
      appendLine("Plan: OSKHETRI Annual (365 Days • No Auto-Pay)")
      appendLine("Method: ${payment.paymentMethod} • Provider: ${payment.providerName}")
      appendLine("Amount: ₹${payment.amountPaise / 100}.00 ${payment.currency}")
      appendLine("Webhook Verified: ${if (payment.webhookSignatureVerified) "YES" else "NO"}")
      appendLine("Reconciled: ${if (payment.reconciled) "YES" else "PENDING"}")
      appendLine("Status: ${payment.status}")
      if (payment.refundAmountPaise > 0L) {
        appendLine("Refund ID: ${payment.refundId} • Refunded: ₹${payment.refundAmountPaise / 100}.00")
      }
    }
  }
}
