package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface OskhetriPart5Dao {
  // --- OTP Security & Rate Limiting ---
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertOtpToken(token: OtpTokenEntity)

  @Update
  suspend fun updateOtpToken(token: OtpTokenEntity)

  @Query(
    """
    SELECT * FROM otp_tokens
    WHERE LOWER(email) = LOWER(:email) AND purpose = :purpose
      AND is_used = 0 AND is_invalidated = 0
    ORDER BY created_at DESC
    LIMIT 1
    """,
  )
  suspend fun findLatestActiveOtp(email: String, purpose: String): OtpTokenEntity?

  @Query(
    """
    UPDATE otp_tokens
    SET is_invalidated = 1
    WHERE LOWER(email) = LOWER(:email) AND purpose = :purpose
      AND is_used = 0 AND is_invalidated = 0
    """,
  )
  suspend fun invalidateActiveOtps(email: String, purpose: String)

  @Query("SELECT * FROM otp_rate_limits WHERE bucket_key = :bucketKey LIMIT 1")
  suspend fun findRateLimit(bucketKey: String): OtpRateLimitEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertRateLimit(rateLimit: OtpRateLimitEntity)

  // --- Product Unit Conversions ---
  @Query("SELECT * FROM unit_conversions WHERE shop_id = :shopId AND is_active = 1 ORDER BY from_unit ASC")
  fun observeUnitConversions(shopId: String): Flow<List<UnitConversionEntity>>

  @Query("SELECT * FROM unit_conversions WHERE shop_id = :shopId AND product_id = :productId AND is_active = 1 ORDER BY from_unit ASC")
  suspend fun getUnitConversionsForProduct(shopId: String, productId: String): List<UnitConversionEntity>

  @Query("SELECT * FROM unit_conversions WHERE shop_id = :shopId AND barcode = :barcode AND is_active = 1 LIMIT 1")
  suspend fun findUnitConversionByBarcode(shopId: String, barcode: String): UnitConversionEntity?

  @Query("SELECT * FROM unit_conversions WHERE shop_id = :shopId AND product_id = :productId AND LOWER(from_unit) = LOWER(:fromUnit) LIMIT 1")
  suspend fun findUnitConversion(shopId: String, productId: String, fromUnit: String): UnitConversionEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertUnitConversion(conversion: UnitConversionEntity)

  @Query("DELETE FROM unit_conversions WHERE shop_id = :shopId AND id = :conversionId")
  suspend fun deleteUnitConversion(shopId: String, conversionId: String)

  // --- Bulk Stock Receiving ---
  @Query("SELECT * FROM bulk_receiving_records WHERE shop_id = :shopId ORDER BY created_at DESC")
  fun observeBulkReceivingRecords(shopId: String): Flow<List<BulkReceivingRecordEntity>>

  @Query("SELECT * FROM bulk_receiving_records WHERE shop_id = :shopId AND id = :receivingId LIMIT 1")
  suspend fun findBulkReceivingRecord(shopId: String, receivingId: String): BulkReceivingRecordEntity?

  @Query("SELECT * FROM bulk_receiving_records WHERE shop_id = :shopId AND idempotency_key = :key LIMIT 1")
  suspend fun findBulkReceivingByIdempotencyKey(shopId: String, key: String): BulkReceivingRecordEntity?

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertBulkReceivingRecord(record: BulkReceivingRecordEntity)

  @Update
  suspend fun updateBulkReceivingRecord(record: BulkReceivingRecordEntity)

  @Query("SELECT * FROM bulk_receiving_items WHERE shop_id = :shopId ORDER BY receiving_id DESC")
  fun observeAllBulkReceivingItems(shopId: String): Flow<List<BulkReceivingItemEntity>>

  @Query("SELECT * FROM bulk_receiving_items WHERE shop_id = :shopId AND receiving_id = :receivingId")
  suspend fun getBulkReceivingItems(shopId: String, receivingId: String): List<BulkReceivingItemEntity>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertBulkReceivingItems(items: List<BulkReceivingItemEntity>)

  // --- Smart Pricing History ---
  @Query("SELECT * FROM price_history WHERE shop_id = :shopId ORDER BY created_at DESC LIMIT 300")
  fun observePriceHistory(shopId: String): Flow<List<PriceHistoryEntity>>

  @Query("SELECT * FROM price_history WHERE shop_id = :shopId AND product_id = :productId ORDER BY created_at DESC")
  suspend fun getPriceHistoryForProduct(shopId: String, productId: String): List<PriceHistoryEntity>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertPriceHistory(entry: PriceHistoryEntity)

  // --- Split Sale Payment Records & Separate Payment Ledgers ---
  @Query("SELECT * FROM sale_payment_records WHERE shop_id = :shopId ORDER BY created_at DESC")
  fun observeSalePaymentRecords(shopId: String): Flow<List<SalePaymentRecordEntity>>

  @Query("SELECT * FROM sale_payment_records WHERE shop_id = :shopId AND bill_id = :billId ORDER BY created_at ASC")
  suspend fun getSalePaymentsForBill(shopId: String, billId: String): List<SalePaymentRecordEntity>

  @Query("SELECT * FROM sale_payment_records WHERE shop_id = :shopId AND id = :paymentRecordId LIMIT 1")
  suspend fun findSalePaymentRecord(shopId: String, paymentRecordId: String): SalePaymentRecordEntity?

  @Query("SELECT * FROM sale_payment_records WHERE shop_id = :shopId AND upi_tr_ref = :trRef LIMIT 1")
  suspend fun findSalePaymentByTrRef(shopId: String, trRef: String): SalePaymentRecordEntity?

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertSalePaymentRecord(record: SalePaymentRecordEntity)

  @Update
  suspend fun updateSalePaymentRecord(record: SalePaymentRecordEntity)

  @Query("SELECT * FROM payment_ledger_entries WHERE shop_id = :shopId ORDER BY created_at DESC")
  fun observePaymentLedgerEntries(shopId: String): Flow<List<PaymentLedgerEntryEntity>>

  @Query("SELECT * FROM payment_ledger_entries WHERE shop_id = :shopId AND ledger_book = :ledgerBook ORDER BY created_at DESC")
  suspend fun getPaymentLedgerSnapshot(shopId: String, ledgerBook: String): List<PaymentLedgerEntryEntity>

  @Query("SELECT * FROM payment_ledger_entries WHERE shop_id = :shopId AND idempotency_key = :key LIMIT 1")
  suspend fun findLedgerEntryByIdempotencyKey(shopId: String, key: String): PaymentLedgerEntryEntity?

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insertPaymentLedgerEntry(entry: PaymentLedgerEntryEntity)

  // --- Multi-Store Branch Governance ---
  @Query("SELECT * FROM shops WHERE owner_user_id = :ownerUserId ORDER BY is_primary_branch DESC, created_at ASC")
  suspend fun getShopsForOwner(ownerUserId: String): List<ShopEntity>
}
