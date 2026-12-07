package com.example

import com.example.core.comms.EmailOtpTransport
import com.example.core.comms.OskhetriOtpEmailTemplates
import com.example.core.comms.SmtpDeliveryResult
import com.example.data.local.BulkReceivingItemEntity
import com.example.data.local.BulkReceivingRecordEntity
import com.example.data.local.OskhetriPart5Dao
import com.example.data.local.OtpPurpose
import com.example.data.local.OtpRateLimitEntity
import com.example.data.local.OtpTokenEntity
import com.example.data.local.PaymentLedgerEntryEntity
import com.example.data.local.PriceHistoryEntity
import com.example.data.local.SalePaymentRecordEntity
import com.example.data.local.ShopEntity
import com.example.data.local.UnitConversionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal class OpsMemoryPart5Dao(
  private val shopsProvider: () -> Map<String, ShopEntity> = { emptyMap() },
) : OskhetriPart5Dao {
  val otpTokens = MutableStateFlow<Map<String, OtpTokenEntity>>(emptyMap())
  val rateLimits = MutableStateFlow<Map<String, OtpRateLimitEntity>>(emptyMap())
  private val unitConversions = MutableStateFlow<Map<String, UnitConversionEntity>>(emptyMap())
  private val bulkRecords = MutableStateFlow<Map<String, BulkReceivingRecordEntity>>(emptyMap())
  private val bulkItems = MutableStateFlow<Map<String, BulkReceivingItemEntity>>(emptyMap())
  private val priceHistory = MutableStateFlow<List<PriceHistoryEntity>>(emptyList())
  private val salePayments = MutableStateFlow<Map<String, SalePaymentRecordEntity>>(emptyMap())
  private val ledgerEntries = MutableStateFlow<List<PaymentLedgerEntryEntity>>(emptyList())

  override suspend fun insertOtpToken(token: OtpTokenEntity) {
    otpTokens.value = otpTokens.value + (token.id to token)
  }

  override suspend fun updateOtpToken(token: OtpTokenEntity) {
    otpTokens.value = otpTokens.value + (token.id to token)
  }

  override suspend fun findLatestActiveOtp(email: String, purpose: String): OtpTokenEntity? {
    return otpTokens.value.values
      .filter { it.email.equals(email, ignoreCase = true) && it.purpose == purpose && !it.isUsed && !it.isInvalidated }
      .maxByOrNull { it.createdAt }
  }

  override suspend fun invalidateActiveOtps(email: String, purpose: String) {
    otpTokens.value = otpTokens.value.mapValues { (_, t) ->
      if (t.email.equals(email, ignoreCase = true) && t.purpose == purpose && !t.isUsed && !t.isInvalidated) {
        t.copy(isInvalidated = true)
      } else t
    }
  }

  override suspend fun findRateLimit(bucketKey: String): OtpRateLimitEntity? = rateLimits.value[bucketKey]

  override suspend fun upsertRateLimit(rateLimit: OtpRateLimitEntity) {
    rateLimits.value = rateLimits.value + (rateLimit.bucketKey to rateLimit)
  }

  override fun observeUnitConversions(shopId: String): Flow<List<UnitConversionEntity>> =
    unitConversions.map { m -> m.values.filter { it.shopId == shopId && it.isActive }.sortedBy { it.fromUnit } }

  override suspend fun getUnitConversionsForProduct(shopId: String, productId: String): List<UnitConversionEntity> =
    unitConversions.value.values.filter { it.shopId == shopId && it.productId == productId && it.isActive }.sortedBy { it.fromUnit }

  override suspend fun findUnitConversionByBarcode(shopId: String, barcode: String): UnitConversionEntity? =
    unitConversions.value.values.firstOrNull { it.shopId == shopId && it.barcode == barcode && it.isActive }

  override suspend fun findUnitConversion(shopId: String, productId: String, fromUnit: String): UnitConversionEntity? =
    unitConversions.value.values.firstOrNull {
      it.shopId == shopId && it.productId == productId && it.fromUnit.equals(fromUnit, ignoreCase = true)
    }

  override suspend fun upsertUnitConversion(conversion: UnitConversionEntity) {
    unitConversions.value = unitConversions.value + (conversion.id to conversion)
  }

  override suspend fun deleteUnitConversion(shopId: String, conversionId: String) {
    if (unitConversions.value[conversionId]?.shopId == shopId) {
      unitConversions.value = unitConversions.value - conversionId
    }
  }

  override fun observeBulkReceivingRecords(shopId: String): Flow<List<BulkReceivingRecordEntity>> =
    bulkRecords.map { m -> m.values.filter { it.shopId == shopId }.sortedByDescending { it.createdAt } }

  override suspend fun findBulkReceivingRecord(shopId: String, receivingId: String): BulkReceivingRecordEntity? =
    bulkRecords.value[receivingId]?.takeIf { it.shopId == shopId }

  override suspend fun findBulkReceivingByIdempotencyKey(shopId: String, key: String): BulkReceivingRecordEntity? =
    bulkRecords.value.values.firstOrNull { it.shopId == shopId && it.idempotencyKey == key }

  override suspend fun insertBulkReceivingRecord(record: BulkReceivingRecordEntity) {
    bulkRecords.value = bulkRecords.value + (record.id to record)
  }

  override suspend fun updateBulkReceivingRecord(record: BulkReceivingRecordEntity) {
    bulkRecords.value = bulkRecords.value + (record.id to record)
  }

  override fun observeAllBulkReceivingItems(shopId: String): Flow<List<BulkReceivingItemEntity>> =
    bulkItems.map { m -> m.values.filter { it.shopId == shopId } }

  override suspend fun getBulkReceivingItems(shopId: String, receivingId: String): List<BulkReceivingItemEntity> =
    bulkItems.value.values.filter { it.shopId == shopId && it.receivingId == receivingId }

  override suspend fun insertBulkReceivingItems(items: List<BulkReceivingItemEntity>) {
    bulkItems.value = bulkItems.value + items.associateBy { it.id }
  }

  override fun observePriceHistory(shopId: String): Flow<List<PriceHistoryEntity>> =
    priceHistory.map { list -> list.filter { it.shopId == shopId } }

  override suspend fun getPriceHistoryForProduct(shopId: String, productId: String): List<PriceHistoryEntity> =
    priceHistory.value.filter { it.shopId == shopId && it.productId == productId }

  override suspend fun insertPriceHistory(entry: PriceHistoryEntity) {
    priceHistory.value = listOf(entry) + priceHistory.value
  }

  override fun observeSalePaymentRecords(shopId: String): Flow<List<SalePaymentRecordEntity>> =
    salePayments.map { m -> m.values.filter { it.shopId == shopId }.sortedByDescending { it.createdAt } }

  override suspend fun getSalePaymentsForBill(shopId: String, billId: String): List<SalePaymentRecordEntity> =
    salePayments.value.values.filter { it.shopId == shopId && it.billId == billId }.sortedBy { it.createdAt }

  override suspend fun findSalePaymentRecord(shopId: String, paymentRecordId: String): SalePaymentRecordEntity? =
    salePayments.value[paymentRecordId]?.takeIf { it.shopId == shopId }

  override suspend fun findSalePaymentByTrRef(shopId: String, trRef: String): SalePaymentRecordEntity? =
    salePayments.value.values.firstOrNull { it.shopId == shopId && it.upiTrRef == trRef }

  override suspend fun insertSalePaymentRecord(record: SalePaymentRecordEntity) {
    salePayments.value = salePayments.value + (record.id to record)
  }

  override suspend fun updateSalePaymentRecord(record: SalePaymentRecordEntity) {
    salePayments.value = salePayments.value + (record.id to record)
  }

  override fun observePaymentLedgerEntries(shopId: String): Flow<List<PaymentLedgerEntryEntity>> =
    ledgerEntries.map { list -> list.filter { it.shopId == shopId } }

  override suspend fun getPaymentLedgerSnapshot(shopId: String, ledgerBook: String): List<PaymentLedgerEntryEntity> =
    ledgerEntries.value.filter { it.shopId == shopId && it.ledgerBook == ledgerBook }

  override suspend fun findLedgerEntryByIdempotencyKey(shopId: String, key: String): PaymentLedgerEntryEntity? =
    ledgerEntries.value.firstOrNull { it.shopId == shopId && it.idempotencyKey == key }

  override suspend fun insertPaymentLedgerEntry(entry: PaymentLedgerEntryEntity) {
    ledgerEntries.value = listOf(entry) + ledgerEntries.value
  }

  override suspend fun getShopsForOwner(ownerUserId: String): List<ShopEntity> =
    shopsProvider().values
      .filter { it.ownerUserId == ownerUserId }
      .sortedWith(compareByDescending<ShopEntity> { it.isPrimaryBranch }.thenBy { it.createdAt })
}

internal data class CapturedEmailDispatch(
  val toEmail: String,
  val recipientName: String,
  val otpCode: String,
  val purpose: OtpPurpose,
  val subject: String,
  val plainText: String,
  val html: String,
)

internal class CapturingTestEmailOtpTransport : EmailOtpTransport {
  val sentEmails = mutableListOf<CapturedEmailDispatch>()
  override val isConfigured: Boolean = true

  override fun describeMode(): String = "TEST_CAPTURE_SMTP"

  override suspend fun sendOtpEmail(
    toEmail: String,
    recipientName: String,
    otpCode: String,
    purpose: OtpPurpose,
    expiryMinutes: Int,
  ): SmtpDeliveryResult {
    val content = OskhetriOtpEmailTemplates.build(recipientName, otpCode, purpose, expiryMinutes)
    sentEmails += CapturedEmailDispatch(
      toEmail = toEmail,
      recipientName = recipientName,
      otpCode = otpCode,
      purpose = purpose,
      subject = content.subject,
      plainText = content.plainTextBody,
      html = content.htmlBody,
    )
    return SmtpDeliveryResult(
      delivered = true,
      configured = true,
      messageId = "<test-${sentEmails.size}@oskhetri.local>",
      transportSummary = describeMode(),
    )
  }

  fun latestOtpFor(email: String, purpose: OtpPurpose? = null): String? =
    sentEmails.lastOrNull {
      it.toEmail.equals(email, ignoreCase = true) && (purpose == null || it.purpose == purpose)
    }?.otpCode
}
