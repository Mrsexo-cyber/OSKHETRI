package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
  tableName = "otp_tokens",
  indices = [
    Index(value = ["email"]),
    Index(value = ["purpose"]),
    Index(value = ["created_at"]),
  ],
)
data class OtpTokenEntity(
  @PrimaryKey val id: String,
  val email: String,
  @ColumnInfo(name = "user_id") val userId: String? = null,
  val purpose: String, // OtpPurpose.name
  @ColumnInfo(name = "otp_hash") val otpHash: String,
  @ColumnInfo(name = "salt_hex") val saltHex: String,
  val attempts: Int = 0,
  @ColumnInfo(name = "max_attempts") val maxAttempts: Int = 5,
  @ColumnInfo(name = "is_used") val isUsed: Boolean = false,
  @ColumnInfo(name = "is_invalidated") val isInvalidated: Boolean = false,
  @ColumnInfo(name = "expires_at") val expiresAt: Long,
  @ColumnInfo(name = "created_at") val createdAt: Long,
  @ColumnInfo(name = "used_at") val usedAt: Long? = null,
  @ColumnInfo(name = "delivery_status") val deliveryStatus: String = "PENDING",
  @ColumnInfo(name = "request_ip_or_device") val requestIpOrDevice: String = "local-device",
)

@Entity(
  tableName = "otp_rate_limits",
)
data class OtpRateLimitEntity(
  @PrimaryKey @ColumnInfo(name = "bucket_key") val bucketKey: String,
  @ColumnInfo(name = "window_start_at") val windowStartAt: Long,
  @ColumnInfo(name = "request_count") val requestCount: Int,
  @ColumnInfo(name = "last_sent_at") val lastSentAt: Long,
  @ColumnInfo(name = "locked_until") val lockedUntil: Long? = null,
)

@Entity(
  tableName = "unit_conversions",
  foreignKeys = [
    ForeignKey(
      entity = ProductEntity::class,
      parentColumns = ["id"],
      childColumns = ["product_id"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["shop_id"]),
    Index(value = ["product_id"]),
    Index(value = ["shop_id", "product_id", "from_unit"], unique = true),
    Index(value = ["barcode"]),
  ],
)
data class UnitConversionEntity(
  @PrimaryKey val id: String,
  @ColumnInfo(name = "shop_id") val shopId: String,
  @ColumnInfo(name = "product_id") val productId: String,
  @ColumnInfo(name = "from_unit") val fromUnit: String,
  @ColumnInfo(name = "to_base_unit") val toBaseUnit: String,
  /**
   * Number of product base units contained in 1 `fromUnit`, scaled by 1000.
   * Examples: 1 bundle = 12 pkt -> 12000; 1 500g pouch (base unit kg) -> 500; 1 kg (base unit g) -> 1000000.
   */
  @ColumnInfo(name = "base_units_per_pack_milli") val baseUnitsPerPackMilli: Long,
  val barcode: String = "",
  @ColumnInfo(name = "pack_selling_price_paise") val packSellingPricePaise: Long? = null,
  @ColumnInfo(name = "pack_purchase_cost_paise") val packPurchaseCostPaise: Long? = null,
  @ColumnInfo(name = "is_default_receive_unit") val isDefaultReceiveUnit: Boolean = false,
  @ColumnInfo(name = "is_quick_sale_unit") val isQuickSaleUnit: Boolean = false,
  @ColumnInfo(name = "is_active") val isActive: Boolean = true,
  @ColumnInfo(name = "created_at") val createdAt: Long,
  @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
  tableName = "bulk_receiving_records",
  indices = [
    Index(value = ["shop_id"]),
    Index(value = ["receipt_number"], unique = true),
    Index(value = ["shop_id", "idempotency_key"], unique = true),
    Index(value = ["created_at"]),
  ],
)
data class BulkReceivingRecordEntity(
  @PrimaryKey val id: String,
  @ColumnInfo(name = "shop_id") val shopId: String,
  @ColumnInfo(name = "receipt_number") val receiptNumber: String,
  @ColumnInfo(name = "idempotency_key") val idempotencyKey: String,
  @ColumnInfo(name = "supplier_id") val supplierId: String? = null,
  @ColumnInfo(name = "supplier_name") val supplierName: String,
  @ColumnInfo(name = "source_location") val sourceLocation: String = "Godown",
  @ColumnInfo(name = "received_date_millis") val receivedDateMillis: Long,
  @ColumnInfo(name = "total_cost_paise") val totalCostPaise: Long,
  @ColumnInfo(name = "total_packs_count") val totalPacksCount: Long,
  @ColumnInfo(name = "total_base_units_milli") val totalBaseUnitsMilli: Long,
  val status: String = "COMPLETED", // COMPLETED, REVERSED, CORRECTED
  @ColumnInfo(name = "reversed_by_id") val reversedById: String? = null,
  val notes: String = "",
  @ColumnInfo(name = "actor_user_id") val actorUserId: String,
  @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
  tableName = "bulk_receiving_items",
  foreignKeys = [
    ForeignKey(
      entity = BulkReceivingRecordEntity::class,
      parentColumns = ["id"],
      childColumns = ["receiving_id"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["shop_id"]),
    Index(value = ["receiving_id"]),
    Index(value = ["product_id"]),
  ],
)
data class BulkReceivingItemEntity(
  @PrimaryKey val id: String,
  @ColumnInfo(name = "shop_id") val shopId: String,
  @ColumnInfo(name = "receiving_id") val receivingId: String,
  @ColumnInfo(name = "product_id") val productId: String,
  @ColumnInfo(name = "product_name") val productName: String,
  @ColumnInfo(name = "variant_id") val variantId: String? = null,
  @ColumnInfo(name = "barcode_scanned") val barcodeScanned: String = "",
  @ColumnInfo(name = "pack_unit_name") val packUnitName: String,
  @ColumnInfo(name = "pack_qty_milli") val packQtyMilli: Long,
  @ColumnInfo(name = "base_units_per_pack_milli") val baseUnitsPerPackMilli: Long,
  @ColumnInfo(name = "total_base_units_milli") val totalBaseUnitsMilli: Long,
  @ColumnInfo(name = "pack_cost_paise") val packCostPaise: Long,
  @ColumnInfo(name = "base_unit_cost_paise") val baseUnitCostPaise: Long,
  @ColumnInfo(name = "line_cost_paise") val lineCostPaise: Long,
  @ColumnInfo(name = "batch_number") val batchNumber: String = "",
  @ColumnInfo(name = "expiry_date_millis") val expiryDateMillis: Long? = null,
)

@Entity(
  tableName = "price_history",
  indices = [
    Index(value = ["shop_id"]),
    Index(value = ["product_id"]),
    Index(value = ["created_at"]),
  ],
)
data class PriceHistoryEntity(
  @PrimaryKey val id: String,
  @ColumnInfo(name = "shop_id") val shopId: String,
  @ColumnInfo(name = "product_id") val productId: String,
  @ColumnInfo(name = "variant_id") val variantId: String? = null,
  @ColumnInfo(name = "product_name") val productName: String,
  @ColumnInfo(name = "old_purchase_cost_paise") val oldPurchaseCostPaise: Long,
  @ColumnInfo(name = "new_purchase_cost_paise") val newPurchaseCostPaise: Long,
  @ColumnInfo(name = "old_mrp_paise") val oldMrpPaise: Long,
  @ColumnInfo(name = "new_mrp_paise") val newMrpPaise: Long,
  @ColumnInfo(name = "old_selling_price_paise") val oldSellingPricePaise: Long,
  @ColumnInfo(name = "new_selling_price_paise") val newSellingPricePaise: Long,
  @ColumnInfo(name = "old_gst_bps") val oldGstBps: Int,
  @ColumnInfo(name = "new_gst_bps") val newGstBps: Int,
  @ColumnInfo(name = "margin_bps") val marginBps: Int,
  val reason: String,
  @ColumnInfo(name = "actor_user_id") val actorUserId: String,
  @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(
  tableName = "sale_payment_records",
  foreignKeys = [
    ForeignKey(
      entity = SaleBillEntity::class,
      parentColumns = ["id"],
      childColumns = ["bill_id"],
      onDelete = ForeignKey.CASCADE,
    ),
  ],
  indices = [
    Index(value = ["shop_id"]),
    Index(value = ["bill_id"]),
    Index(value = ["shop_id", "idempotency_key"], unique = true),
    Index(value = ["upi_tr_ref"]),
  ],
)
data class SalePaymentRecordEntity(
  @PrimaryKey val id: String,
  @ColumnInfo(name = "shop_id") val shopId: String,
  @ColumnInfo(name = "bill_id") val billId: String,
  @ColumnInfo(name = "bill_number") val billNumber: String,
  @ColumnInfo(name = "tender_type") val tenderType: String, // CASH, UPI, KHATA, CARD, BANK
  @ColumnInfo(name = "amount_paise") val amountPaise: Long,
  @ColumnInfo(name = "refunded_paise") val refundedPaise: Long = 0L,
  val status: String = PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name,
  @ColumnInfo(name = "upi_vpa_used") val upiVpaUsed: String = "",
  @ColumnInfo(name = "upi_tr_ref") val upiTrRef: String = "",
  @ColumnInfo(name = "provider_name") val providerName: String = "",
  @ColumnInfo(name = "provider_payment_id") val providerPaymentId: String? = null,
  @ColumnInfo(name = "webhook_verified") val webhookVerified: Boolean = false,
  val reconciled: Boolean = false,
  @ColumnInfo(name = "idempotency_key") val idempotencyKey: String,
  val notes: String = "",
  @ColumnInfo(name = "actor_user_id") val actorUserId: String,
  @ColumnInfo(name = "created_at") val createdAt: Long,
  @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
  tableName = "payment_ledger_entries",
  indices = [
    Index(value = ["shop_id"]),
    Index(value = ["ledger_book"]),
    Index(value = ["reference_id"]),
    Index(value = ["shop_id", "idempotency_key"], unique = true),
    Index(value = ["created_at"]),
  ],
)
data class PaymentLedgerEntryEntity(
  @PrimaryKey val id: String,
  @ColumnInfo(name = "shop_id") val shopId: String,
  @ColumnInfo(name = "ledger_book") val ledgerBook: String, // CUSTOMER_PAYMENTS or OSKHETRI_SUBSCRIPTION
  @ColumnInfo(name = "entry_kind") val entryKind: String, // LedgerEntryKind.name
  @ColumnInfo(name = "reference_id") val referenceId: String,
  @ColumnInfo(name = "reference_number") val referenceNumber: String,
  @ColumnInfo(name = "payment_record_id") val paymentRecordId: String? = null,
  @ColumnInfo(name = "tender_type") val tenderType: String,
  @ColumnInfo(name = "amount_paise") val amountPaise: Long,
  val status: String, // PaymentLifecycleStatus.name
  @ColumnInfo(name = "vpa_or_account") val vpaOrAccount: String = "",
  @ColumnInfo(name = "idempotency_key") val idempotencyKey: String,
  val notes: String = "",
  @ColumnInfo(name = "actor_user_id") val actorUserId: String,
  @ColumnInfo(name = "created_at") val createdAt: Long,
)
