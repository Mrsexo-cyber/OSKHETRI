package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.compliance.PricingComplianceEngine
import com.example.core.inventory.UnitConversionEngine
import com.example.core.money.DiscountType
import com.example.core.money.KiranaMoney
import com.example.core.money.TaxMode
import com.example.core.payments.UpiQrGenerator
import com.example.core.security.IdGenerator
import com.example.core.security.TenantAuthorizationGuard
import com.example.core.serialization.JsonCodec
import com.example.core.serialization.SimpleJsonParser
import com.example.data.local.AuditEventEntity
import com.example.data.local.BillStatus
import com.example.data.local.CatalogInventoryDao
import com.example.data.local.HeldBillEntity
import com.example.data.local.KhataEntryType
import com.example.data.local.KhataLedgerEntryEntity
import com.example.data.local.LedgerEntryKind
import com.example.data.local.OskhetriDatabase
import com.example.data.local.OskhetriPart5Dao
import com.example.data.local.PaymentLedgerBook
import com.example.data.local.PaymentLedgerEntryEntity
import com.example.data.local.PaymentLifecycleStatus
import com.example.data.local.PermissionKey
import com.example.data.local.PosKhataDao
import com.example.data.local.RbacShopDao
import com.example.data.local.RoleCode
import com.example.data.local.SaleBillEntity
import com.example.data.local.SaleBillItemEntity
import com.example.data.local.SalePaymentRecordEntity
import com.example.data.local.StockMovementEntity
import com.example.data.local.StockMovementType
import com.example.data.local.SyncQueueEntity
import com.example.data.local.SyncStatus
import com.example.data.local.TenantOperationsDao
import com.example.data.local.TransactionEntity
import com.example.data.local.TransactionType
import kotlinx.coroutines.flow.Flow

data class PosCartLineInput(
  val productId: String,
  val variantId: String? = null,
  val productName: String,
  val variantLabel: String = "",
  val unit: String,
  val qtyMilli: Long,
  val unitPricePaise: Long,
  val purchaseCostPaise: Long = 0L,
  val discountPaise: Long = 0L,
  val gstBps: Int = 500,
  val isLooseWeight: Boolean = false,
  val isRupeeMode: Boolean = false,
  val baseUnitsPerSaleUnitMilli: Long = KiranaMoney.MILLI_SCALE,
  val conversionId: String? = null,
)

data class SplitTenderInput(
  val tenderType: String, // CASH, UPI, CARD, BANK
  val amountPaise: Long,
  val upiVpaUsed: String = "",
  val upiTrRef: String = "",
  val verifiedImmediately: Boolean = false,
  val notes: String = "",
)

data class PosCheckoutRequest(
  val actorUserId: String,
  val shopId: String,
  val idempotencyKey: String,
  val lines: List<PosCartLineInput>,
  val paymentMode: String, // CASH, UPI, CARD, KHATA, SPLIT
  val taxMode: TaxMode = TaxMode.INCLUSIVE,
  val billDiscountType: DiscountType = DiscountType.FLAT_PAISE,
  val billDiscountValue: Long = 0L,
  val customerId: String? = null,
  val cashTenderedPaise: Long = 0L,
  val khataPortionPaise: Long = 0L,
  val notes: String = "",
  val resumedHeldBillId: String? = null,
  val splitTenders: List<SplitTenderInput> = emptyList(),
  val ageVerified: Boolean = false,
  val upiVpaUsed: String = "",
  val upiTrRef: String = "",
  val upiVerifiedImmediately: Boolean = false,
)

data class CompletedBillResult(
  val bill: SaleBillEntity,
  val items: List<SaleBillItemEntity>,
  val duplicatePrevented: Boolean = false,
  val paymentRecords: List<SalePaymentRecordEntity> = emptyList(),
)

class DuplicateTransactionException(message: String) : IllegalStateException(message)

class PosRepository(
  private val tenantDao: TenantOperationsDao,
  private val catalogDao: CatalogInventoryDao,
  private val posKhataDao: PosKhataDao,
  private val part5Dao: OskhetriPart5Dao,
  private val rbacDao: RbacShopDao,
  private val guard: TenantAuthorizationGuard,
  private val db: OskhetriDatabase? = null,
) {
  private suspend fun <T> runAtomic(block: suspend () -> T): T {
    return db?.withTransaction { block() } ?: block()
  }

  fun observeHeldBills(shopId: String): Flow<List<HeldBillEntity>> = posKhataDao.observeHeldBills(shopId)

  fun observeSaleBills(shopId: String): Flow<List<SaleBillEntity>> = posKhataDao.observeSaleBills(shopId)

  fun observeAllBillItems(shopId: String): Flow<List<SaleBillItemEntity>> = posKhataDao.observeAllSaleBillItems(shopId)

  fun observeSalePaymentRecords(shopId: String): Flow<List<SalePaymentRecordEntity>> =
    part5Dao.observeSalePaymentRecords(shopId)

  fun observePaymentLedgerEntries(shopId: String): Flow<List<PaymentLedgerEntryEntity>> =
    part5Dao.observePaymentLedgerEntries(shopId)

  suspend fun getBillItems(shopId: String, billId: String): List<SaleBillItemEntity> =
    posKhataDao.getBillItems(shopId, billId)

  suspend fun getSalePaymentsForBill(shopId: String, billId: String): List<SalePaymentRecordEntity> =
    part5Dao.getSalePaymentsForBill(shopId, billId)

  suspend fun holdBill(
    actorUserId: String,
    shopId: String,
    label: String,
    customerId: String?,
    customerName: String,
    taxMode: TaxMode,
    discountType: DiscountType,
    discountValue: Long,
    lines: List<PosCartLineInput>,
  ): Result<HeldBillEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.BILLING_CREATE)
    require(lines.isNotEmpty()) { "Add at least one item before holding a bill." }

    val lineCalcs = lines.map {
      KiranaMoney.calculateLine(it.unitPricePaise, it.qtyMilli, it.gstBps, it.discountPaise, taxMode)
    }
    val totals = KiranaMoney.calculateBillTotals(lineCalcs, discountType, discountValue)
    val cartJson = JsonCodec.encode(
      lines.map { line ->
        linkedMapOf(
          "productId" to line.productId,
          "variantId" to line.variantId,
          "productName" to line.productName,
          "variantLabel" to line.variantLabel,
          "unit" to line.unit,
          "qtyMilli" to line.qtyMilli,
          "unitPricePaise" to line.unitPricePaise,
          "purchaseCostPaise" to line.purchaseCostPaise,
          "discountPaise" to line.discountPaise,
          "gstBps" to line.gstBps,
          "isLooseWeight" to line.isLooseWeight,
          "isRupeeMode" to line.isRupeeMode,
          "baseUnitsPerSaleUnitMilli" to line.baseUnitsPerSaleUnitMilli,
          "conversionId" to line.conversionId,
        )
      },
    )
    val now = System.currentTimeMillis()
    val held = HeldBillEntity(
      id = IdGenerator.newUuid(),
      shopId = shopId,
      label = label.trim().ifEmpty { "Counter Hold ${(now % 1000)}" },
      customerId = customerId,
      customerName = customerName.ifBlank { "Walk-in Customer" },
      discountType = discountType.name,
      discountValue = discountValue,
      taxMode = taxMode.name,
      cartJson = cartJson,
      itemCount = lines.size,
      totalPaise = totals.grandTotalPaise,
      createdAt = now,
      updatedAt = now,
    )
    posKhataDao.upsertHeldBill(held)
    held
  }

  fun parseHeldCartLines(heldBill: HeldBillEntity): List<PosCartLineInput> {
    val rawList = SimpleJsonParser.parseArray(heldBill.cartJson)
    return rawList.mapNotNull { entry ->
      @Suppress("UNCHECKED_CAST")
      val map = entry as? Map<String, Any?> ?: return@mapNotNull null
      PosCartLineInput(
        productId = map["productId"]?.toString().orEmpty(),
        variantId = map["variantId"]?.toString(),
        productName = map["productName"]?.toString().orEmpty(),
        variantLabel = map["variantLabel"]?.toString().orEmpty(),
        unit = map["unit"]?.toString() ?: "pcs",
        qtyMilli = (map["qtyMilli"] as? Number)?.toLong() ?: 1000L,
        unitPricePaise = (map["unitPricePaise"] as? Number)?.toLong() ?: 0L,
        purchaseCostPaise = (map["purchaseCostPaise"] as? Number)?.toLong() ?: 0L,
        discountPaise = (map["discountPaise"] as? Number)?.toLong() ?: 0L,
        gstBps = (map["gstBps"] as? Number)?.toInt() ?: 500,
        isLooseWeight = map["isLooseWeight"] as? Boolean ?: false,
        isRupeeMode = map["isRupeeMode"] as? Boolean ?: false,
        baseUnitsPerSaleUnitMilli = (map["baseUnitsPerSaleUnitMilli"] as? Number)?.toLong() ?: KiranaMoney.MILLI_SCALE,
        conversionId = map["conversionId"]?.toString(),
      )
    }
  }

  suspend fun discardHeldBill(actorUserId: String, shopId: String, heldId: String): Result<Unit> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.BILLING_CREATE)
    posKhataDao.deleteHeldBill(shopId, heldId)
  }

  suspend fun completeBill(request: PosCheckoutRequest): Result<CompletedBillResult> = runCatching {
    val perm = if (request.paymentMode.equals("KHATA", ignoreCase = true) || request.khataPortionPaise > 0L) {
      PermissionKey.KHATA_WRITE
    } else {
      PermissionKey.BILLING_CREATE
    }
    guard.authorize(request.actorUserId, request.shopId, perm)
    require(request.idempotencyKey.isNotBlank()) { "Checkout idempotency key is required." }
    require(request.lines.isNotEmpty()) { "Add at least one item to complete the bill." }

    // Duplicate prevention: return cleanly if the exact checkout key was already committed
    posKhataDao.findSaleBillByIdempotencyKey(request.shopId, request.idempotencyKey)?.let { existing ->
      val items = posKhataDao.getBillItems(request.shopId, existing.id)
      val recs = part5Dao.getSalePaymentsForBill(request.shopId, existing.id)
      return@runCatching CompletedBillResult(
        bill = existing,
        items = items,
        duplicatePrevented = true,
        paymentRecords = recs,
      )
    }

    // Legal compliance validation on every line (MRP lock, sealed packaging, statutory 18+/21+ age check)
    for (line in request.lines) {
      require(line.qtyMilli > 0L) { "Line quantity must be positive for ${line.productName}." }
      require(line.baseUnitsPerSaleUnitMilli > 0L) { "Conversion factor must be positive for ${line.productName}." }
      val prod = catalogDao.findProduct(request.shopId, line.productId)
      val variant = line.variantId?.takeIf { it.isNotBlank() }?.let { catalogDao.findVariant(request.shopId, it) }
      if (prod != null) {
        PricingComplianceEngine.validatePosLineSale(
          product = prod,
          billedUnitPricePaise = line.unitPricePaise,
          baseUnitsPerSaleUnitMilli = line.baseUnitsPerSaleUnitMilli,
          isLooseSaleAttempt = line.isLooseWeight,
          ageVerifiedAttested = request.ageVerified,
          variant = variant,
        )
      }
    }

    val customer = request.customerId?.takeIf { it.isNotBlank() }?.let { tenantDao.findCustomer(request.shopId, it) }
    val normalizedMode = request.paymentMode.trim().uppercase()
    if ((normalizedMode == "KHATA" || request.khataPortionPaise > 0L) && customer == null) {
      throw IllegalArgumentException("Select a customer account for Khata billing.")
    }

    val calcs = request.lines.map {
      KiranaMoney.calculateLine(it.unitPricePaise, it.qtyMilli, it.gstBps, it.discountPaise, request.taxMode)
    }
    val totals = KiranaMoney.calculateBillTotals(calcs, request.billDiscountType, request.billDiscountValue)
    require(totals.grandTotalPaise > 0L) { "Bill total must be greater than ₹0." }

    val khataAmount = when (normalizedMode) {
      "KHATA" -> totals.grandTotalPaise
      "SPLIT" -> request.khataPortionPaise.coerceIn(0L, totals.grandTotalPaise)
      else -> 0L
    }
    val payableNonKhata = (totals.grandTotalPaise - khataAmount).coerceAtLeast(0L)

    val shop = rbacDao.findShopById(request.shopId)
    val defaultVpa = request.upiVpaUsed.ifBlank { shop?.upiId.orEmpty() }.trim()
    val resolvedTenders: List<SplitTenderInput> = when {
      request.splitTenders.isNotEmpty() -> {
        request.splitTenders.filter { it.amountPaise > 0L }.also { list ->
          require(list.isNotEmpty() || khataAmount > 0L) { "Enter at least one tender amount." }
          val nonCashTotal = list.filter { !it.tenderType.equals("CASH", ignoreCase = true) }.sumOf { it.amountPaise }
          require(nonCashTotal <= payableNonKhata) {
            "Non-cash tenders (₹${nonCashTotal / 100.0}) exceed payable bill balance (₹${payableNonKhata / 100.0})."
          }
        }
      }
      normalizedMode == "KHATA" -> emptyList()
      normalizedMode == "CASH" -> {
        if (request.cashTenderedPaise > 0L && request.cashTenderedPaise < payableNonKhata) {
          throw IllegalArgumentException("Cash tendered is less than payable bill total.")
        }
        listOf(SplitTenderInput("CASH", payableNonKhata, verifiedImmediately = true))
      }
      normalizedMode == "UPI" -> {
        val trRef = request.upiTrRef.ifBlank { UpiQrGenerator.newUniqueTransactionRef("POS") }
        listOf(
          SplitTenderInput(
            tenderType = "UPI",
            amountPaise = payableNonKhata,
            upiVpaUsed = defaultVpa,
            upiTrRef = trRef,
            verifiedImmediately = request.upiVerifiedImmediately,
          ),
        )
      }
      normalizedMode == "SPLIT" -> {
        // Backward-compatible legacy SPLIT callers (without splitTenders list): use cashTenderedPaise if given
        val cashPortion = if (request.cashTenderedPaise > 0L) {
          minOf(request.cashTenderedPaise, payableNonKhata)
        } else {
          payableNonKhata
        }
        val upiPortion = (payableNonKhata - cashPortion).coerceAtLeast(0L)
        buildList {
          if (cashPortion > 0L) {
            add(SplitTenderInput("CASH", cashPortion, verifiedImmediately = true))
          }
          if (upiPortion > 0L) {
            add(
              SplitTenderInput(
                tenderType = "UPI",
                amountPaise = upiPortion,
                upiVpaUsed = defaultVpa,
                upiTrRef = request.upiTrRef.ifBlank { UpiQrGenerator.newUniqueTransactionRef("POS") },
                verifiedImmediately = request.upiVerifiedImmediately,
              ),
            )
          }
        }
      }
      else -> {
        // CARD / BANK / OTHER
        listOf(SplitTenderInput(normalizedMode, payableNonKhata, verifiedImmediately = true))
      }
    }

    val billId = IdGenerator.newUuid()
    val billNumber = IdGenerator.newReferenceNumber("INV")
    val now = System.currentTimeMillis()

    var cashTenderSum = 0L
    var cashApplied = 0L
    var confirmedUpiApplied = 0L
    var confirmedOtherApplied = 0L
    var hasUnverifiedUpi = false

    val paymentEntities = mutableListOf<SalePaymentRecordEntity>()
    val ledgerEntities = mutableListOf<PaymentLedgerEntryEntity>()

    // Track remaining non-khata balance to allocate cash cleanly (so excess cash stays cashChangePaise)
    var remainingToCover = payableNonKhata
    // Allocate non-cash tenders first against payableNonKhata
    val nonCashTenders = resolvedTenders.filter { !it.tenderType.equals("CASH", ignoreCase = true) }
    val cashTenders = resolvedTenders.filter { it.tenderType.equals("CASH", ignoreCase = true) }

    nonCashTenders.forEachIndexed { idx, t ->
      val mode = t.tenderType.trim().uppercase()
      val appliedAmt = t.amountPaise.coerceAtMost(remainingToCover)
      if (appliedAmt > 0L) {
        remainingToCover -= appliedAmt
        val isUpi = mode == "UPI"
        val isConfirmed = if (isUpi) t.verifiedImmediately else true
        if (!isConfirmed) hasUnverifiedUpi = true
        if (isUpi && isConfirmed) confirmedUpiApplied += appliedAmt
        if (!isUpi && isConfirmed) confirmedOtherApplied += appliedAmt

        val trRef = if (isUpi) t.upiTrRef.ifBlank { UpiQrGenerator.newUniqueTransactionRef("UPI") } else ""
        val vpa = if (isUpi) t.upiVpaUsed.ifBlank { defaultVpa } else ""
        val recStatus = if (isConfirmed) {
          PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
        } else {
          PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name
        }
        val recId = IdGenerator.newUuid()
        paymentEntities += SalePaymentRecordEntity(
          id = recId,
          shopId = request.shopId,
          billId = billId,
          billNumber = billNumber,
          tenderType = mode,
          amountPaise = appliedAmt,
          status = recStatus,
          upiVpaUsed = vpa,
          upiTrRef = trRef,
          webhookVerified = isConfirmed && isUpi,
          reconciled = isConfirmed,
          idempotencyKey = "${request.idempotencyKey}_pay_nc_$idx",
          notes = t.notes.ifBlank {
            if (isUpi && !isConfirmed) "Awaiting bank/Merchant UPI reconciliation ($vpa)" else "$mode payment"
          },
          actorUserId = request.actorUserId,
          createdAt = now,
          updatedAt = now,
        )
        ledgerEntities += PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = request.shopId,
          ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
          entryKind = LedgerEntryKind.COLLECTION.name,
          referenceId = billId,
          referenceNumber = billNumber,
          paymentRecordId = recId,
          tenderType = mode,
          amountPaise = appliedAmt,
          status = recStatus,
          vpaOrAccount = vpa.ifBlank { mode },
          idempotencyKey = "${request.idempotencyKey}_lgr_nc_$idx",
          notes = if (isUpi && !isConfirmed) "QR / UPI Unverified pending reconciliation (ref $trRef)" else "POS $mode collection",
          actorUserId = request.actorUserId,
          createdAt = now,
        )
      }
    }

    cashTenders.forEachIndexed { idx, t ->
      cashTenderSum += t.amountPaise
      val appliedCash = t.amountPaise.coerceAtMost(remainingToCover)
      if (appliedCash > 0L) {
        remainingToCover -= appliedCash
        cashApplied += appliedCash
        val recId = IdGenerator.newUuid()
        paymentEntities += SalePaymentRecordEntity(
          id = recId,
          shopId = request.shopId,
          billId = billId,
          billNumber = billNumber,
          tenderType = "CASH",
          amountPaise = appliedCash,
          status = PaymentLifecycleStatus.PAYMENT_CONFIRMED.name,
          reconciled = true,
          idempotencyKey = "${request.idempotencyKey}_pay_cash_$idx",
          notes = t.notes.ifBlank { "Cash counter tender" },
          actorUserId = request.actorUserId,
          createdAt = now,
          updatedAt = now,
        )
        ledgerEntities += PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = request.shopId,
          ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
          entryKind = LedgerEntryKind.COLLECTION.name,
          referenceId = billId,
          referenceNumber = billNumber,
          paymentRecordId = recId,
          tenderType = "CASH",
          amountPaise = appliedCash,
          status = PaymentLifecycleStatus.PAYMENT_CONFIRMED.name,
          vpaOrAccount = "CASH_DRAWER",
          idempotencyKey = "${request.idempotencyKey}_lgr_cash_$idx",
          notes = "Cash drawer inflow for $billNumber",
          actorUserId = request.actorUserId,
          createdAt = now,
        )
      }
    }

    val effectiveCashTendered = maxOf(request.cashTenderedPaise, cashTenderSum)
    val changePaise = if (cashApplied > 0L && effectiveCashTendered > cashApplied) {
      KiranaMoney.calculateCashChangePaise(cashApplied, effectiveCashTendered)
    } else {
      0L
    }

    val confirmedPaidTotal = cashApplied + confirmedUpiApplied + confirmedOtherApplied
    val outstandingPaise = (totals.grandTotalPaise - confirmedPaidTotal - khataAmount).coerceAtLeast(0L)
    val billPaymentStatus = when {
      hasUnverifiedUpi -> PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name
      outstandingPaise > 0L -> PaymentLifecycleStatus.PAYMENT_PENDING.name
      else -> PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
    }

    val billItems = request.lines.mapIndexed { idx, line ->
      val calc = calcs[idx]
      SaleBillItemEntity(
        id = IdGenerator.newUuid(),
        shopId = request.shopId,
        billId = billId,
        productId = line.productId,
        variantId = line.variantId,
        productName = line.productName,
        variantLabel = line.variantLabel,
        unit = line.unit,
        qtyMilli = line.qtyMilli,
        returnedQtyMilli = 0L,
        unitPricePaise = line.unitPricePaise,
        purchaseCostPaise = line.purchaseCostPaise,
        discountPaise = line.discountPaise,
        gstBps = line.gstBps,
        taxablePaise = calc.taxablePaise,
        gstPaise = calc.gstPaise,
        lineTotalPaise = calc.totalPaise,
        isLooseWeight = line.isLooseWeight,
        isRupeeMode = line.isRupeeMode,
      )
    }

    val bill = SaleBillEntity(
      id = billId,
      shopId = request.shopId,
      billNumber = billNumber,
      idempotencyKey = request.idempotencyKey,
      actorUserId = request.actorUserId,
      customerId = customer?.id,
      customerName = customer?.name ?: "Walk-in Customer",
      subtotalPaise = totals.subtotalBeforeDiscountPaise,
      discountPaise = totals.lineDiscountsPaise + totals.billDiscountPaise,
      taxablePaise = totals.totalTaxablePaise,
      cgstPaise = totals.totalCgstPaise,
      sgstPaise = totals.totalSgstPaise,
      totalGstPaise = totals.totalGstPaise,
      grandTotalPaise = totals.grandTotalPaise,
      paymentMode = normalizedMode,
      paymentStatus = billPaymentStatus,
      cashTenderedPaise = effectiveCashTendered,
      cashChangePaise = changePaise,
      paidAmountPaise = confirmedPaidTotal,
      paidCashPaise = cashApplied,
      paidUpiPaise = confirmedUpiApplied,
      paidOtherPaise = confirmedOtherApplied,
      outstandingPaise = outstandingPaise,
      khataAmountPaise = khataAmount,
      taxMode = request.taxMode.name,
      status = BillStatus.COMPLETED.name,
      returnedPaise = 0L,
      notes = request.notes.trim(),
      syncStatus = SyncStatus.PENDING.name,
      createdAt = now,
    )

    runAtomic {
      posKhataDao.insertSaleBill(bill)
      posKhataDao.insertSaleBillItems(billItems)
      paymentEntities.forEach { part5Dao.insertSalePaymentRecord(it) }
      ledgerEntities.forEach { part5Dao.insertPaymentLedgerEntry(it) }

      // Deduct base-unit stock, consume FEFO batches, and log traceable StockMovements
      for (line in request.lines) {
        val baseDeductMilli = UnitConversionEngine.convertPackQtyToBaseMilli(
          packQtyMilli = line.qtyMilli,
          baseUnitsPerPackMilli = line.baseUnitsPerSaleUnitMilli,
        )
        val prod = catalogDao.findProduct(request.shopId, line.productId) ?: continue
        val currentMilli = KiranaMoney.doubleToMilli(prod.stockQty)
        val afterMilli = (currentMilli - baseDeductMilli).coerceAtLeast(0L)
        tenantDao.upsertProduct(
          prod.copy(
            stockQty = KiranaMoney.milliToDouble(afterMilli),
            soldUnitsMilli = prod.soldUnitsMilli + baseDeductMilli,
            lastSoldAt = now,
            syncStatus = SyncStatus.PENDING.name,
            updatedAt = now,
          ),
        )

        if (!line.variantId.isNullOrBlank()) {
          catalogDao.findVariant(request.shopId, line.variantId)?.let { variant ->
            catalogDao.upsertVariant(
              variant.copy(
                stockMilli = (variant.stockMilli - baseDeductMilli).coerceAtLeast(0L),
                updatedAt = now,
              ),
            )
          }
        }

        // FEFO Batch consumption
        var toConsume = baseDeductMilli
        var consumedBatchId: String? = null
        val batches = catalogDao.getAvailableBatches(request.shopId, line.productId)
        for (batch in batches) {
          if (toConsume <= 0L) break
          val take = minOf(toConsume, batch.qtyRemainingMilli)
          if (consumedBatchId == null) consumedBatchId = batch.id
          catalogDao.upsertBatch(batch.copy(qtyRemainingMilli = batch.qtyRemainingMilli - take))
          toConsume -= take
        }

        catalogDao.insertMovement(
          StockMovementEntity(
            id = IdGenerator.newUuid(),
            shopId = request.shopId,
            productId = prod.id,
            productName = prod.name,
            variantId = line.variantId,
            batchId = consumedBatchId,
            movementType = StockMovementType.SALE_OUT.name,
            deltaMilli = -baseDeductMilli,
            balanceAfterMilli = afterMilli,
            referenceType = "sale_bill",
            referenceId = billId,
            reason = "POS Bill $billNumber (${KiranaMoney.formatMilli(line.qtyMilli, line.unit)})",
            actorUserId = request.actorUserId,
            createdAt = now,
          ),
        )
      }

      val itemSummary = billItems.joinToString(", ") {
        "${it.productName} x${KiranaMoney.formatMilli(it.qtyMilli, it.unit)}"
      }
      if (confirmedPaidTotal > 0L) {
        tenantDao.insertTransaction(
          TransactionEntity(
            id = IdGenerator.newUuid(),
            shopId = request.shopId,
            actorUserId = request.actorUserId,
            customerId = customer?.id,
            referenceNumber = billNumber,
            idempotencyKey = "${request.idempotencyKey}_sale",
            linkedBillId = billId,
            txType = TransactionType.SALE.name,
            paymentMode = normalizedMode,
            amountPaise = confirmedPaidTotal,
            notes = itemSummary.take(180),
            syncStatus = SyncStatus.PENDING.name,
            createdAt = now,
          ),
        )
      }

      if (customer != null) {
        val earnedPoints = if (totals.grandTotalPaise >= 5_000L) {
          (totals.grandTotalPaise / 10_000L).toInt().coerceAtLeast(1)
        } else {
          0
        }
        val newBalance = customer.khataBalancePaise + khataAmount
        tenantDao.upsertCustomer(
          customer.copy(
            khataBalancePaise = newBalance,
            loyaltyPoints = customer.loyaltyPoints + earnedPoints,
            lastPurchaseAt = now,
            syncStatus = SyncStatus.PENDING.name,
            updatedAt = now,
          ),
        )

        if (khataAmount > 0L) {
          posKhataDao.insertKhataEntry(
            KhataLedgerEntryEntity(
              id = IdGenerator.newUuid(),
              shopId = request.shopId,
              customerId = customer.id,
              entryType = KhataEntryType.CREDIT.name,
              billId = billId,
              billNumber = billNumber,
              itemsSummary = itemSummary,
              amountPaise = khataAmount,
              balanceAfterPaise = newBalance,
              paymentMode = normalizedMode,
              dueDateMillis = customer.dueDateMillis,
              idempotencyKey = "${request.idempotencyKey}_khata",
              notes = request.notes.trim().ifEmpty { "POS Khata Bill $billNumber" },
              actorUserId = request.actorUserId,
              createdAt = now,
            ),
          )
          part5Dao.insertPaymentLedgerEntry(
            PaymentLedgerEntryEntity(
              id = IdGenerator.newUuid(),
              shopId = request.shopId,
              ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
              entryKind = LedgerEntryKind.CHARGE.name,
              referenceId = billId,
              referenceNumber = billNumber,
              tenderType = "KHATA",
              amountPaise = khataAmount,
              status = PaymentLifecycleStatus.PAYMENT_PENDING.name,
              vpaOrAccount = customer.name,
              idempotencyKey = "${request.idempotencyKey}_lgr_khata",
              notes = "Khata Udhaar posted on $billNumber",
              actorUserId = request.actorUserId,
              createdAt = now,
            ),
          )
          tenantDao.insertTransaction(
            TransactionEntity(
              id = IdGenerator.newUuid(),
              shopId = request.shopId,
              actorUserId = request.actorUserId,
              customerId = customer.id,
              referenceNumber = "$billNumber-KH",
              idempotencyKey = "${request.idempotencyKey}_khata_tx",
              linkedBillId = billId,
              txType = TransactionType.KHATA_CREDIT.name,
              paymentMode = "KHATA",
              amountPaise = khataAmount,
              notes = itemSummary.take(180),
              syncStatus = SyncStatus.PENDING.name,
              createdAt = now,
            ),
          )
        }
      }

      if (!request.resumedHeldBillId.isNullOrBlank()) {
        posKhataDao.deleteHeldBill(request.shopId, request.resumedHeldBillId)
      }

      enqueuePosSync(
        shopId = request.shopId,
        entityType = "sale_bill",
        entityId = billId,
        operation = "CREATE",
        idempotencyKey = request.idempotencyKey,
        payload = mapOf(
          "billId" to billId,
          "billNumber" to billNumber,
          "grandTotalPaise" to totals.grandTotalPaise,
          "paymentMode" to normalizedMode,
          "paymentStatus" to billPaymentStatus,
          "itemCount" to billItems.size,
        ),
      )

      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = request.shopId,
          actorUserId = request.actorUserId,
          action = "POS_BILL_COMPLETED",
          entityType = "sale_bill",
          entityId = billId,
          summary = "Completed $billNumber ($normalizedMode • $billPaymentStatus) total ₹${totals.grandTotalPaise / 100.0}, cash ₹${cashApplied / 100.0}, outstanding ₹${outstandingPaise / 100.0}",
          createdAt = now,
        ),
      )
    }

    CompletedBillResult(
      bill = bill,
      items = billItems,
      duplicatePrevented = false,
      paymentRecords = paymentEntities,
    )
  }

  /**
   * Verifies or rejects a pending/unverified UPI/QR payment after bank SMS/merchant app check or webhook.
   * Only authorized staff (Owner / Manager / Cashier) may reconcile; updates bill totals atomically.
   */
  suspend fun verifyOrReconcileSalePayment(
    actorUserId: String,
    shopId: String,
    paymentRecordId: String,
    confirmed: Boolean,
    bankReferenceNote: String = "",
  ): Result<SalePaymentRecordEntity> = runCatching {
    val authCtx = guard.authorize(actorUserId, shopId, PermissionKey.BILLING_CREATE)
    if (!confirmed && authCtx.roleCode == RoleCode.CASHIER) {
      throw SecurityException("Only Owners and Managers can mark a pending UPI payment as Failed.")
    }
    val record = part5Dao.findSalePaymentRecord(shopId, paymentRecordId)
      ?: throw IllegalArgumentException("Payment record not found.")
    if (record.status == PaymentLifecycleStatus.PAYMENT_CONFIRMED.name && confirmed) {
      return@runCatching record
    }
    val bill = posKhataDao.findSaleBill(shopId, record.billId)
      ?: throw IllegalArgumentException("Linked bill not found.")

    val now = System.currentTimeMillis()
    val nextStatus = if (confirmed) {
      PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
    } else {
      PaymentLifecycleStatus.PAYMENT_FAILED.name
    }
    val updatedRec = record.copy(
      status = nextStatus,
      reconciled = confirmed,
      webhookVerified = confirmed,
      providerPaymentId = bankReferenceNote.trim().ifBlank { record.providerPaymentId },
      notes = if (confirmed) {
        "Verified (${bankReferenceNote.trim().ifBlank { "Manual/Bank Reconciliation" }})"
      } else {
        "Payment Failed/Unreceived (${bankReferenceNote.trim().ifBlank { "Reconciliation rejected" }})"
      },
      updatedAt = now,
    )

    runAtomic {
      part5Dao.updateSalePaymentRecord(updatedRec)
      val billPayments = part5Dao.getSalePaymentsForBill(shopId, bill.id)
      val cashConfirmed = billPayments.filter {
        it.tenderType == "CASH" && it.status == PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
      }.sumOf { (it.amountPaise - it.refundedPaise).coerceAtLeast(0L) }
      val upiConfirmed = billPayments.filter {
        it.tenderType == "UPI" && it.status == PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
      }.sumOf { (it.amountPaise - it.refundedPaise).coerceAtLeast(0L) }
      val otherConfirmed = billPayments.filter {
        it.tenderType != "CASH" && it.tenderType != "UPI" && it.status == PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
      }.sumOf { (it.amountPaise - it.refundedPaise).coerceAtLeast(0L) }
      val totalConfirmed = cashConfirmed + upiConfirmed + otherConfirmed
      val newOutstanding = (bill.grandTotalPaise - totalConfirmed - bill.khataAmountPaise).coerceAtLeast(0L)
      val stillHasUnverified = billPayments.any { it.status == PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name }
      val newBillStatus = when {
        stillHasUnverified -> PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name
        newOutstanding > 0L -> PaymentLifecycleStatus.PAYMENT_PENDING.name
        else -> PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
      }

      posKhataDao.updateSaleBill(
        bill.copy(
          paymentStatus = newBillStatus,
          paidAmountPaise = totalConfirmed,
          paidCashPaise = cashConfirmed,
          paidUpiPaise = upiConfirmed,
          paidOtherPaise = otherConfirmed,
          outstandingPaise = newOutstanding,
          syncStatus = SyncStatus.PENDING.name,
        ),
      )

      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
          entryKind = if (confirmed) LedgerEntryKind.COLLECTION.name else LedgerEntryKind.REVERSAL.name,
          referenceId = bill.id,
          referenceNumber = bill.billNumber,
          paymentRecordId = record.id,
          tenderType = record.tenderType,
          amountPaise = record.amountPaise,
          status = nextStatus,
          vpaOrAccount = record.upiVpaUsed.ifBlank { record.tenderType },
          idempotencyKey = "reconcile_${record.id}_$now",
          notes = updatedRec.notes,
          actorUserId = actorUserId,
          createdAt = now,
        ),
      )

      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = if (confirmed) "UPI_PAYMENT_RECONCILED" else "UPI_PAYMENT_MARKED_FAILED",
          entityType = "sale_payment",
          entityId = record.id,
          summary = "${record.tenderType} ₹${record.amountPaise / 100.0} on ${bill.billNumber} marked $nextStatus",
          createdAt = now,
        ),
      )
    }
    updatedRec
  }

  /**
   * Collects an additional partial payment toward a bill's remaining outstanding balance.
   */
  suspend fun recordAdditionalSalePayment(
    actorUserId: String,
    shopId: String,
    billId: String,
    tenderType: String,
    amountPaise: Long,
    upiVpaUsed: String = "",
    upiTrRef: String = "",
    verifiedImmediately: Boolean = false,
    idempotencyKey: String = IdGenerator.newUuid(),
  ): Result<SalePaymentRecordEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.BILLING_CREATE)
    require(amountPaise > 0L) { "Payment amount must be greater than ₹0." }
    val bill = posKhataDao.findSaleBill(shopId, billId) ?: throw IllegalArgumentException("Bill not found.")
    require(amountPaise <= bill.outstandingPaise) {
      "Amount ₹${amountPaise / 100.0} exceeds remaining bill balance ₹${bill.outstandingPaise / 100.0}."
    }

    val mode = tenderType.trim().uppercase()
    val isUpi = mode == "UPI"
    val isConfirmed = if (isUpi) verifiedImmediately else true
    val recStatus = if (isConfirmed) PaymentLifecycleStatus.PAYMENT_CONFIRMED.name else PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name
    val now = System.currentTimeMillis()
    val trRef = if (isUpi) upiTrRef.ifBlank { UpiQrGenerator.newUniqueTransactionRef("PART") } else ""
    val rec = SalePaymentRecordEntity(
      id = IdGenerator.newUuid(),
      shopId = shopId,
      billId = bill.id,
      billNumber = bill.billNumber,
      tenderType = mode,
      amountPaise = amountPaise,
      status = recStatus,
      upiVpaUsed = if (isUpi) upiVpaUsed.trim() else "",
      upiTrRef = trRef,
      webhookVerified = isConfirmed && isUpi,
      reconciled = isConfirmed,
      idempotencyKey = idempotencyKey,
      notes = "Partial balance payment ($mode)",
      actorUserId = actorUserId,
      createdAt = now,
      updatedAt = now,
    )

    runAtomic {
      part5Dao.insertSalePaymentRecord(rec)
      val addedCash = if (mode == "CASH" && isConfirmed) amountPaise else 0L
      val addedUpi = if (isUpi && isConfirmed) amountPaise else 0L
      val addedOther = if (mode != "CASH" && !isUpi && isConfirmed) amountPaise else 0L
      val nextConfirmedTotal = bill.paidAmountPaise + addedCash + addedUpi + addedOther
      val nextOutstanding = (bill.grandTotalPaise - nextConfirmedTotal - bill.khataAmountPaise).coerceAtLeast(0L)
      val nextBillStatus = when {
        !isConfirmed -> PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name
        nextOutstanding > 0L -> PaymentLifecycleStatus.PAYMENT_PENDING.name
        else -> PaymentLifecycleStatus.PAYMENT_CONFIRMED.name
      }

      posKhataDao.updateSaleBill(
        bill.copy(
          paymentStatus = nextBillStatus,
          paidAmountPaise = nextConfirmedTotal,
          paidCashPaise = bill.paidCashPaise + addedCash,
          paidUpiPaise = bill.paidUpiPaise + addedUpi,
          paidOtherPaise = bill.paidOtherPaise + addedOther,
          outstandingPaise = nextOutstanding,
          syncStatus = SyncStatus.PENDING.name,
        ),
      )

      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
          entryKind = LedgerEntryKind.COLLECTION.name,
          referenceId = bill.id,
          referenceNumber = bill.billNumber,
          paymentRecordId = rec.id,
          tenderType = mode,
          amountPaise = amountPaise,
          status = recStatus,
          vpaOrAccount = upiVpaUsed.ifBlank { mode },
          idempotencyKey = "${idempotencyKey}_lgr",
          notes = "Partial balance settlement on ${bill.billNumber}",
          actorUserId = actorUserId,
          createdAt = now,
        ),
      )

      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "PARTIAL_PAYMENT_RECORDED",
          entityType = "sale_bill",
          entityId = bill.id,
          summary = "Recorded $mode partial ₹${amountPaise / 100.0} on ${bill.billNumber} ($recStatus)",
          createdAt = now,
        ),
      )
    }
    rec
  }

  /**
   * Refunds a specific payment tender (Cash or UPI) without exceeding its refundable balance.
   */
  suspend fun refundSalePaymentTender(
    actorUserId: String,
    shopId: String,
    paymentRecordId: String,
    refundAmountPaise: Long,
    reason: String,
    idempotencyKey: String = IdGenerator.newUuid(),
  ): Result<SalePaymentRecordEntity> = runCatching {
    val authCtx = guard.authorize(actorUserId, shopId, PermissionKey.BILLING_CREATE)
    if (authCtx.roleCode == RoleCode.CASHIER) {
      throw SecurityException("Only Owners and Managers can issue tender refunds.")
    }
    require(refundAmountPaise > 0L) { "Refund amount must be greater than ₹0." }
    val rec = part5Dao.findSalePaymentRecord(shopId, paymentRecordId)
      ?: throw IllegalArgumentException("Payment record not found.")
    val refundable = (rec.amountPaise - rec.refundedPaise).coerceAtLeast(0L)
    require(refundAmountPaise <= refundable) {
      "Refund ₹${refundAmountPaise / 100.0} exceeds refundable tender amount ₹${refundable / 100.0}."
    }

    val bill = posKhataDao.findSaleBill(shopId, rec.billId)
      ?: throw IllegalArgumentException("Linked bill not found.")
    val now = System.currentTimeMillis()
    val nextRefunded = rec.refundedPaise + refundAmountPaise
    val nextStatus = if (nextRefunded >= rec.amountPaise) {
      PaymentLifecycleStatus.REFUNDED.name
    } else {
      PaymentLifecycleStatus.PARTIALLY_REFUNDED.name
    }
    val updatedRec = rec.copy(
      refundedPaise = nextRefunded,
      status = nextStatus,
      notes = "Refunded ₹${refundAmountPaise / 100.0}: ${reason.ifBlank { "Counter refund" }}",
      updatedAt = now,
    )

    runAtomic {
      part5Dao.updateSalePaymentRecord(updatedRec)
      val cashDec = if (rec.tenderType == "CASH") refundAmountPaise else 0L
      val upiDec = if (rec.tenderType == "UPI" && rec.reconciled) refundAmountPaise else 0L
      val otherDec = if (rec.tenderType != "CASH" && rec.tenderType != "UPI" && rec.reconciled) refundAmountPaise else 0L
      posKhataDao.updateSaleBill(
        bill.copy(
          paidCashPaise = (bill.paidCashPaise - cashDec).coerceAtLeast(0L),
          paidUpiPaise = (bill.paidUpiPaise - upiDec).coerceAtLeast(0L),
          paidOtherPaise = (bill.paidOtherPaise - otherDec).coerceAtLeast(0L),
          paidAmountPaise = (bill.paidAmountPaise - cashDec - upiDec - otherDec).coerceAtLeast(0L),
          returnedPaise = (bill.returnedPaise + refundAmountPaise).coerceAtMost(bill.grandTotalPaise),
          paymentStatus = nextStatus,
          syncStatus = SyncStatus.PENDING.name,
        ),
      )

      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
          entryKind = LedgerEntryKind.REFUND.name,
          referenceId = bill.id,
          referenceNumber = bill.billNumber,
          paymentRecordId = rec.id,
          tenderType = rec.tenderType,
          amountPaise = refundAmountPaise,
          status = nextStatus,
          vpaOrAccount = rec.upiVpaUsed.ifBlank { rec.tenderType },
          idempotencyKey = idempotencyKey,
          notes = reason.ifBlank { "Payment refund on ${bill.billNumber}" },
          actorUserId = actorUserId,
          createdAt = now,
        ),
      )
      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "TENDER_PAYMENT_REFUNDED",
          entityType = "sale_payment",
          entityId = rec.id,
          summary = "Refunded ₹${refundAmountPaise / 100.0} (${rec.tenderType}) on ${bill.billNumber}",
          createdAt = now,
        ),
      )
    }
    updatedRec
  }

  suspend fun returnBillItems(
    actorUserId: String,
    shopId: String,
    billId: String,
    itemIdToReturnMilli: Map<String, Long>,
    refundMode: String, // CASH, UPI, KHATA_ADJUST
    reason: String,
    idempotencyKey: String,
  ): Result<SaleBillEntity> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.BILLING_CREATE)
    val bill = posKhataDao.findSaleBill(shopId, billId)
      ?: throw IllegalArgumentException("Bill not found.")
    val items = posKhataDao.getBillItems(shopId, billId)
    val requestedItems = items.filter { (itemIdToReturnMilli[it.id] ?: 0L) > 0L }
    require(requestedItems.isNotEmpty()) { "Select at least one item quantity to return." }

    val now = System.currentTimeMillis()
    var refundPaise = 0L

    runAtomic {
      for (item in requestedItems) {
        val reqMilli = itemIdToReturnMilli[item.id] ?: 0L
        val returnableMilli = (item.qtyMilli - item.returnedQtyMilli).coerceAtLeast(0L)
        val actualReturnMilli = reqMilli.coerceAtMost(returnableMilli)
        if (actualReturnMilli <= 0L) continue

        val itemRefund = if (actualReturnMilli == item.qtyMilli) {
          item.lineTotalPaise
        } else {
          KiranaMoney.lineGrossPaise(
            unitPricePaise = (item.lineTotalPaise * KiranaMoney.MILLI_SCALE) / item.qtyMilli.coerceAtLeast(1L),
            qtyMilli = actualReturnMilli,
          ).coerceAtMost(item.lineTotalPaise)
        }
        refundPaise += itemRefund

        posKhataDao.updateSaleBillItem(
          item.copy(returnedQtyMilli = item.returnedQtyMilli + actualReturnMilli),
        )

        catalogDao.findProduct(shopId, item.productId)?.let { prod ->
          val afterMilli = KiranaMoney.doubleToMilli(prod.stockQty) + actualReturnMilli
          tenantDao.upsertProduct(
            prod.copy(
              stockQty = KiranaMoney.milliToDouble(afterMilli),
              syncStatus = SyncStatus.PENDING.name,
              updatedAt = now,
            ),
          )
          if (!item.variantId.isNullOrBlank()) {
            catalogDao.findVariant(shopId, item.variantId)?.let { v ->
              catalogDao.upsertVariant(v.copy(stockMilli = v.stockMilli + actualReturnMilli, updatedAt = now))
            }
          }
          catalogDao.insertMovement(
            StockMovementEntity(
              id = IdGenerator.newUuid(),
              shopId = shopId,
              productId = prod.id,
              productName = prod.name,
              variantId = item.variantId,
              movementType = StockMovementType.SALE_RETURN_IN.name,
              deltaMilli = actualReturnMilli,
              balanceAfterMilli = afterMilli,
              referenceType = "sale_return",
              referenceId = billId,
              reason = reason.ifBlank { "Return against ${bill.billNumber}" },
              actorUserId = actorUserId,
              createdAt = now,
            ),
          )
        }
      }

      require(refundPaise > 0L) { "Selected items have already been returned." }

      val updatedItems = posKhataDao.getBillItems(shopId, billId)
      val allReturned = updatedItems.all { it.returnedQtyMilli >= it.qtyMilli }
      val newReturnedTotal = (bill.returnedPaise + refundPaise).coerceAtMost(bill.grandTotalPaise)
      val updatedBill = bill.copy(
        status = if (allReturned) BillStatus.RETURNED.name else BillStatus.PARTIALLY_RETURNED.name,
        returnedPaise = newReturnedTotal,
        syncStatus = SyncStatus.PENDING.name,
      )
      posKhataDao.updateSaleBill(updatedBill)

      val ref = IdGenerator.newReferenceNumber("RET")
      tenantDao.insertTransaction(
        TransactionEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          customerId = bill.customerId,
          referenceNumber = ref,
          idempotencyKey = idempotencyKey,
          linkedBillId = bill.id,
          txType = TransactionType.SALE_RETURN.name,
          paymentMode = refundMode,
          amountPaise = refundPaise,
          notes = "Return for ${bill.billNumber}: $reason",
          syncStatus = SyncStatus.PENDING.name,
          createdAt = now,
        ),
      )

      part5Dao.insertPaymentLedgerEntry(
        PaymentLedgerEntryEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          ledgerBook = PaymentLedgerBook.CUSTOMER_PAYMENTS.name,
          entryKind = LedgerEntryKind.REFUND.name,
          referenceId = bill.id,
          referenceNumber = bill.billNumber,
          tenderType = refundMode,
          amountPaise = refundPaise,
          status = PaymentLifecycleStatus.REFUNDED.name,
          vpaOrAccount = refundMode,
          idempotencyKey = "${idempotencyKey}_lgr_ret",
          notes = "Return refund on ${bill.billNumber}: $reason",
          actorUserId = actorUserId,
          createdAt = now,
        ),
      )

      if (refundMode == "KHATA_ADJUST" && bill.customerId != null) {
        tenantDao.findCustomer(shopId, bill.customerId)?.let { customer ->
          val nextBal = (customer.khataBalancePaise - refundPaise).coerceAtLeast(0L)
          tenantDao.upsertCustomer(
            customer.copy(khataBalancePaise = nextBal, syncStatus = SyncStatus.PENDING.name, updatedAt = now),
          )
          posKhataDao.insertKhataEntry(
            KhataLedgerEntryEntity(
              id = IdGenerator.newUuid(),
              shopId = shopId,
              customerId = customer.id,
              entryType = KhataEntryType.RETURN_ADJUSTMENT.name,
              billId = bill.id,
              billNumber = bill.billNumber,
              itemsSummary = reason.ifBlank { "Bill return refund" },
              amountPaise = refundPaise,
              balanceAfterPaise = nextBal,
              paymentMode = "RETURN",
              idempotencyKey = "${idempotencyKey}_kh_ret",
              notes = "Return adjustment for ${bill.billNumber}",
              actorUserId = actorUserId,
              createdAt = now,
            ),
          )
        }
      }

      enqueuePosSync(
        shopId = shopId,
        entityType = "sale_return",
        entityId = bill.id,
        operation = "RETURN",
        idempotencyKey = idempotencyKey,
        payload = mapOf(
          "billId" to bill.id,
          "refundPaise" to refundPaise,
          "refundMode" to refundMode,
        ),
      )

      tenantDao.insertAuditEvent(
        AuditEventEntity(
          id = IdGenerator.newUuid(),
          shopId = shopId,
          actorUserId = actorUserId,
          action = "POS_BILL_RETURNED",
          entityType = "sale_bill",
          entityId = bill.id,
          summary = "Refunded ₹${refundPaise / 100.0} on ${bill.billNumber} via $refundMode",
          createdAt = now,
        ),
      )
    }

    posKhataDao.findSaleBill(shopId, billId)!!
  }

  private suspend fun enqueuePosSync(
    shopId: String,
    entityType: String,
    entityId: String,
    operation: String,
    idempotencyKey: String,
    payload: Map<String, Any?>,
  ) {
    val now = System.currentTimeMillis()
    tenantDao.enqueueSyncItem(
      SyncQueueEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        entityType = entityType,
        entityId = entityId,
        operation = operation,
        idempotencyKey = idempotencyKey,
        payloadJson = JsonCodec.encode(payload),
        status = SyncStatus.PENDING.name,
        createdAt = now,
        updatedAt = now,
      ),
    )
  }
}
