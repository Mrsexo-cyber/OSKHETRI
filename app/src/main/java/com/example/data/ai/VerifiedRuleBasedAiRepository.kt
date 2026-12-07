package com.example.data.ai

import com.example.data.analytics.AnalyticsAndGrowthEngine
import com.example.data.local.BulkReceivingRecordEntity
import com.example.data.local.CashLedgerEntryEntity
import com.example.data.local.CustomerEntity
import com.example.data.local.CustomerRewardOfferEntity
import com.example.data.local.CustomerSegment
import com.example.data.local.PaymentLifecycleStatus
import com.example.data.local.ProductEntity
import com.example.data.local.PurchaseInvoiceEntity
import com.example.data.local.SaleBillEntity
import com.example.data.local.SaleBillItemEntity
import com.example.data.local.SalePaymentRecordEntity
import com.example.data.local.StockBatchEntity
import com.example.data.local.SupplierEntity
import com.example.data.local.TransactionEntity
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VerifiedShopAiContext(
  val shopName: String,
  val products: List<ProductEntity> = emptyList(),
  val customers: List<CustomerEntity> = emptyList(),
  val saleBills: List<SaleBillEntity> = emptyList(),
  val saleBillItems: List<SaleBillItemEntity> = emptyList(),
  val suppliers: List<SupplierEntity> = emptyList(),
  val purchaseInvoices: List<PurchaseInvoiceEntity> = emptyList(),
  val transactions: List<TransactionEntity> = emptyList(),
  val cashEntries: List<CashLedgerEntryEntity> = emptyList(),
  val rewardsAndOffers: List<CustomerRewardOfferEntity> = emptyList(),
  val salePayments: List<SalePaymentRecordEntity> = emptyList(),
  val stockBatches: List<StockBatchEntity> = emptyList(),
  val bulkReceivings: List<BulkReceivingRecordEntity> = emptyList(),
)

/**
 * Reliable rule-based Kirana Business Assistant powered strictly by verified SQLite shop records.
 * - Uses local calendar midnight consistently with AnalyticsAndGrowthEngine.
 * - Never fabricates sales, stock, customer, UPI confirmation, or supplier figures.
 * - Read-only analytics only: any state-changing action requires explicit user confirmation in the module.
 */
class VerifiedRuleBasedAiRepository(
  private val contextProvider: () -> VerifiedShopAiContext = { VerifiedShopAiContext("Kirana Store") },
) : AiRepository {
  override val isLiveGeminiConnected: Boolean = false

  override suspend fun askWithContext(
    context: VerifiedShopAiContext,
    prompt: String,
  ): Result<AiAssistantReply> = evaluatePrompt(context, context.shopName, prompt)

  override suspend fun askKiranaAssistant(
    shopName: String,
    prompt: String,
  ): Result<AiAssistantReply> = evaluatePrompt(contextProvider(), shopName, prompt)

  private fun evaluatePrompt(
    ctx: VerifiedShopAiContext,
    shopName: String,
    prompt: String,
  ): Result<AiAssistantReply> {
    val cleanPrompt = prompt.trim()
    if (cleanPrompt.isEmpty()) {
      return Result.failure(IllegalArgumentException("Enter a Kirana business question first."))
    }

    val effectiveShop = ctx.shopName.ifBlank { shopName }
    val now = System.currentTimeMillis()
    val report = AnalyticsAndGrowthEngine.computeStoreAnalytics(
      products = ctx.products,
      customers = ctx.customers,
      saleBills = ctx.saleBills,
      saleBillItems = ctx.saleBillItems,
      suppliers = ctx.suppliers,
      purchaseInvoices = ctx.purchaseInvoices,
      transactions = ctx.transactions,
      cashEntries = ctx.cashEntries,
      nowMillis = now,
    )
    val growth = AnalyticsAndGrowthEngine.computeCustomerGrowth(
      customers = ctx.customers,
      saleBills = ctx.saleBills,
      saleBillItems = ctx.saleBillItems,
      rewardsAndOffers = ctx.rewardsAndOffers,
      nowMillis = now,
    )

    val q = cleanPrompt.lowercase(Locale.ROOT)
    val answer = when {
      containsAny(q, "slow", "dead stock", "not selling", "unsold") -> {
        buildSlowMovingAnswer(effectiveShop, report)
      }
      containsAny(q, "expir", "batch", "shelf life") -> {
        buildExpiryAnswer(effectiveShop, ctx.stockBatches, ctx.products, now)
      }
      containsAny(q, "upi", "unverified", "split", "reconcil", "pending payment", "outstanding") &&
        !containsAny(q, "supplier", "vendor", "distributor", "payable") -> {
        buildUpiAndPaymentAnswer(effectiveShop, ctx.saleBills, ctx.salePayments)
      }
      containsAny(q, "bulk", "godown", "receive", "bundle", "carton") -> {
        buildBulkReceivingAnswer(effectiveShop, ctx.bulkReceivings)
      }
      containsAny(q, "valuation", "inventory value", "stock value") -> {
        buildValuationAnswer(effectiveShop, report, ctx.products)
      }
      containsAny(q, "today", "sale", "revenue", "billing", "turnover") &&
        !containsAny(q, "fastest", "selling fastest", "top") -> {
        buildTodaySalesAnswer(effectiveShop, report, ctx.saleBills, now)
      }
      containsAny(q, "restock", "reorder", "low stock", "out of stock", "shortage") -> {
        buildRestockAnswer(effectiveShop, ctx.products)
      }
      containsAny(q, "overdue", "khata", "udhaar", "unpaid", "due payment") &&
        !containsAny(q, "supplier", "vendor", "distributor") -> {
        buildOverdueKhataAnswer(effectiveShop, report, now)
      }
      containsAny(q, "fastest", "top selling", "best selling", "popular", "fast moving") -> {
        buildFastestSellingAnswer(effectiveShop, report)
      }
      containsAny(q, "expense", "spending", "cost", "withdrawal", "margin", "profit") -> {
        buildExpensesAndProfitAnswer(effectiveShop, report)
      }
      containsAny(q, "inactive", "dormant", "lost customer", "not visited", "retention") -> {
        buildInactiveCustomersAnswer(effectiveShop, growth.profiles)
      }
      containsAny(q, "supplier", "vendor", "distributor", "payable", "dues") -> {
        buildSupplierDuesAnswer(effectiveShop, ctx.suppliers)
      }
      else -> {
        buildExecutiveOverviewAnswer(effectiveShop, report, ctx.products, growth.profiles, ctx.suppliers, ctx.salePayments)
      }
    }

    return Result.success(
      AiAssistantReply(
        answer = answer,
        isPlaceholder = false,
        notice = "Local Store Data Assistant (Read-Only) • Computed from local SQLite store database records. Any ledger, price, or stock action requires manual confirmation.",
      ),
    )
  }

  private fun buildTodaySalesAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
    bills: List<SaleBillEntity>,
    now: Long,
  ): String = buildString {
    appendLine("Today's Local Store Sales — $shopName")
    appendLine()
    if (report.dailyBillCount == 0 && report.dailyRevenuePaise == 0L) {
      appendLine("No completed POS sales recorded today yet.")
      appendLine("All-time net POS sales: ${rs(report.totalNetRevenuePaise)} across ${report.totalBillCount} bill(s).")
    } else {
      appendLine("• Today's Net Sales (Billed): ${rs(report.dailyRevenuePaise)} across ${report.dailyBillCount} bill(s)")
      val todayAvg = if (report.dailyBillCount > 0) report.dailyRevenuePaise / report.dailyBillCount else 0L
      appendLine("• Today's Avg Bill Value: ${rs(todayAvg)}")
      val localStart = AnalyticsAndGrowthEngine.startOfLocalDay(now)
      val todayBills = bills.filter { it.createdAt >= localStart }
      val cashIn = todayBills.sumOf { if (it.paidCashPaise > 0L) it.paidCashPaise else if (it.paymentMode == "CASH") it.paidAmountPaise else 0L }
      val upiConfirmed = todayBills.sumOf { it.paidUpiPaise }
      val khataAdded = todayBills.sumOf { it.khataAmountPaise }
      val outstanding = todayBills.sumOf { it.outstandingPaise }
      appendLine("• Cash Counter Inflow: ${rs(cashIn)} | Confirmed UPI: ${rs(upiConfirmed)}")
      if (khataAdded > 0L || outstanding > 0L) {
        appendLine("• Khata Credit: ${rs(khataAdded)} | Pending/Unverified Balance: ${rs(outstanding)}")
      }
    }
    appendLine()
    appendLine("Profitability Summary (Distinct from Revenue):")
    appendLine("• Total Net Revenue: ${rs(report.totalNetRevenuePaise)} (Returns: ${rs(report.totalReturnsPaise)})")
    appendLine("• Gross Margin (Revenue - COGS): ${rs(report.grossMarginPaise)} (${String.format(Locale.US, "%.1f", report.grossMarginPercent)}%)")
    appendLine("• Estimated Net Profit (after ${rs(report.totalExpensesPaise)} expenses): ${rs(report.estimatedNetProfitPaise)}")
  }

  private fun buildSlowMovingAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
  ): String = buildString {
    appendLine("Slow-Moving Stock Report — $shopName")
    appendLine()
    if (report.slowMovingProducts.isEmpty()) {
      appendLine("No slow-moving stock detected. All in-stock items have healthy sales velocity.")
    } else {
      appendLine("${report.slowMovingProducts.size} SKU(s) with low velocity or no sales in 21+ days:")
      report.slowMovingProducts.take(12).forEachIndexed { idx, p ->
        val tiedCapital = (p.purchaseCostPaise * p.stockQty).toLong()
        appendLine("${idx + 1}. ${p.name} — On hand: ${p.stockQty} ${p.unit} • Sold: ${String.format(Locale.US, "%.1f", p.soldUnitsMilli / 1000.0)} ${p.unit} • Tied capital: ${rs(tiedCapital)}")
      }
    }
  }

  private fun buildExpiryAnswer(
    shopName: String,
    batches: List<StockBatchEntity>,
    products: List<ProductEntity>,
    now: Long,
  ): String = buildString {
    val thirtyDays = now + 30L * 86_400_000L
    val nameMap = products.associate { it.id to it.name }
    val expiring = batches.filter {
      it.qtyRemainingMilli > 0L && it.expiryDateMillis != null && it.expiryDateMillis <= thirtyDays
    }.sortedBy { it.expiryDateMillis }
    val fmt = SimpleDateFormat("dd MMM yyyy", Locale.US)
    appendLine("Near-Expiry & Expired Batch Alerts — $shopName")
    appendLine()
    if (expiring.isEmpty()) {
      appendLine("No active stock batches are expiring within the next 30 days.")
    } else {
      expiring.take(12).forEachIndexed { idx, b ->
        val tag = if ((b.expiryDateMillis ?: 0L) < now) "EXPIRED" else "EXPIRING SOON"
        val dateStr = b.expiryDateMillis?.let { fmt.format(Date(it)) } ?: "--"
        appendLine("${idx + 1}. ${nameMap[b.productId] ?: b.productId} [$tag] — Batch ${b.batchNumber} • Qty: ${b.qtyRemainingMilli / 1000.0} • Exp: $dateStr")
      }
    }
  }

  private fun buildUpiAndPaymentAnswer(
    shopName: String,
    bills: List<SaleBillEntity>,
    payments: List<SalePaymentRecordEntity>,
  ): String = buildString {
    val unverifiedUpi = payments.filter { it.tenderType == "UPI" && it.status == PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name }
    val confirmedUpi = payments.filter { it.tenderType == "UPI" && it.status == PaymentLifecycleStatus.PAYMENT_CONFIRMED.name }
    val partialBills = bills.filter { it.outstandingPaise > 0L }
    appendLine("UPI Reconciliation & Split Payments — $shopName")
    appendLine()
    appendLine("• Confirmed UPI Collections: ${rs(confirmedUpi.sumOf { (it.amountPaise - it.refundedPaise).coerceAtLeast(0L) })} (${confirmedUpi.size} tx)")
    appendLine("• Pending / Unverified UPI QR: ${rs(unverifiedUpi.sumOf { it.amountPaise })} (${unverifiedUpi.size} tx — awaiting confirmation)")
    appendLine("• Bills with Open Balance: ${partialBills.size} (Total pending: ${rs(partialBills.sumOf { it.outstandingPaise })})")
    if (unverifiedUpi.isNotEmpty()) {
      appendLine()
      appendLine("Pending UPI Entries (verify in Payments & Settlement before counting as settled):")
      unverifiedUpi.take(8).forEachIndexed { idx, p ->
        appendLine("${idx + 1}. ${p.billNumber} • ${rs(p.amountPaise)} -> VPA ${p.upiVpaUsed.ifBlank { "default" }} (Ref: ${p.upiTrRef})")
      }
    }
  }

  private fun buildBulkReceivingAnswer(
    shopName: String,
    bulkRecords: List<BulkReceivingRecordEntity>,
  ): String = buildString {
    appendLine("Godown Bulk Stock Receiving Summary — $shopName")
    appendLine()
    if (bulkRecords.isEmpty()) {
      appendLine("No godown bulk receiving records logged yet. Open Purchases -> Bulk Receive to record carton/bundle stock.")
    } else {
      val completed = bulkRecords.filter { it.status == "COMPLETED" }
      appendLine("• Completed Bulk Receipts: ${completed.size} (Total units added: ${String.format(Locale.US, "%.1f", completed.sumOf { it.totalBaseUnitsMilli } / 1000.0)} base units)")
      appendLine("• Total Bulk Purchase Value: ${rs(completed.sumOf { it.totalCostPaise })}")
      bulkRecords.take(6).forEachIndexed { idx, r ->
        appendLine("${idx + 1}. ${r.receiptNumber} (${r.status}) — ${r.sourceLocation} • ${r.supplierName} • ${rs(r.totalCostPaise)}")
      }
    }
  }

  private fun buildValuationAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
    products: List<ProductEntity>,
  ): String = buildString {
    appendLine("Inventory Valuation Report — $shopName")
    appendLine()
    appendLine("• Catalog SKUs: ${products.size}")
    appendLine("• Inventory Valuation (Purchase Cost): ${rs(report.inventoryCostValuationPaise)}")
    appendLine("• Inventory Valuation (Retail Selling): ${rs(report.inventoryRetailValuationPaise)}")
    val potentialMargin = (report.inventoryRetailValuationPaise - report.inventoryCostValuationPaise).coerceAtLeast(0L)
    appendLine("• Potential Gross Retail Margin in Stock: ${rs(potentialMargin)}")
  }

  private fun buildRestockAnswer(shopName: String, products: List<ProductEntity>): String = buildString {
    val low = products.filter { it.stockQty <= it.reorderLevel }.sortedBy { it.stockQty }
    appendLine("Restock Alert Report — $shopName")
    appendLine()
    if (products.isEmpty()) {
      appendLine("Catalog is empty. Add products in Inventory to track reorder thresholds.")
    } else if (low.isEmpty()) {
      appendLine("All ${products.size} catalog SKU(s) are currently above their reorder levels.")
    } else {
      appendLine("${low.size} product(s) are at or below reorder threshold:")
      low.take(12).forEachIndexed { idx, p ->
        val targetOrder = (maxOf(p.reorderLevel * 2.0, 5.0) - p.stockQty).coerceAtLeast(1.0)
        val estCost = (p.purchaseCostPaise * targetOrder).toLong()
        appendLine("${idx + 1}. ${p.name} — On hand: ${p.stockQty} ${p.unit} (Reorder <= ${p.reorderLevel}) • Suggested PO: +${String.format(Locale.US, "%.1f", targetOrder)} ${p.unit} (~${rs(estCost)})")
      }
      appendLine()
      appendLine("Confirmation Required: Open Purchases -> Purchase Orders or Bulk Receive to approve stock intake.")
    }
  }

  private fun buildOverdueKhataAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
    now: Long,
  ): String = buildString {
    appendLine("Overdue Khata Payments — $shopName")
    appendLine()
    appendLine("Total Khata Receivable: ${rs(report.outstandingCustomerBalancesPaise)}")
    if (report.overdueCustomers.isEmpty()) {
      appendLine("0 customer accounts are currently past their due date.")
    } else {
      appendLine("${report.overdueCustomers.size} customer(s) have overdue balances:")
      report.overdueCustomers.sortedByDescending { it.khataBalancePaise }.forEachIndexed { idx, c ->
        val daysOver = c.dueDateMillis?.let { ((now - it) / 86_400_000L).coerceAtLeast(1L) } ?: 0L
        appendLine("${idx + 1}. ${c.name} (+91 ${c.phone}) — Due: ${rs(c.khataBalancePaise)} • ${daysOver}d overdue • WhatsApp Opt-in: ${if (c.whatsappOptIn) "Yes" else "Opted Out"}")
      }
      appendLine()
      appendLine("Approval Required: Use WhatsApp Center to review drafts and manually send payment reminders.")
    }
  }

  private fun buildFastestSellingAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
  ): String = buildString {
    appendLine("Fastest-Selling Products — $shopName")
    appendLine()
    if (report.topSellingProducts.isEmpty()) {
      appendLine("No POS sales velocity recorded yet. Complete bills in POS to rank top movers.")
    } else {
      report.topSellingProducts.take(10).forEachIndexed { idx, item ->
        val margin = item.revenuePaise - item.cogsPaise
        appendLine("${idx + 1}. ${item.productName} — Sold: ${String.format(Locale.US, "%.2f", item.soldQtyMilli / 1000.0)} ${item.unit} • Rev: ${rs(item.revenuePaise)} • Gross Margin: ${rs(margin)} • Stock left: ${item.stockQty}")
      }
    }
  }

  private fun buildExpensesAndProfitAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
  ): String = buildString {
    appendLine("Major Expenses & Profit Estimate — $shopName")
    appendLine()
    appendLine("• Total Recorded Expenses: ${rs(report.totalExpensesPaise)}")
    appendLine("• Owner Withdrawals: ${rs(report.ownerWithdrawalsPaise)} (tracked separately from store expenses)")
    if (report.expenseCategoriesPaise.isEmpty()) {
      appendLine("No store expenses logged yet.")
    } else {
      appendLine("Breakdown by category:")
      report.expenseCategoriesPaise.entries.sortedByDescending { it.value }.forEach { (cat, amt) ->
        appendLine("  - $cat: ${rs(amt)}")
      }
    }
    appendLine()
    appendLine("Store Profitability Breakdown (Distinct from Revenue):")
    appendLine("• Net Sales Revenue: ${rs(report.totalNetRevenuePaise)}")
    appendLine("• Cost of Goods Sold (COGS): ${rs(report.totalCogsPaise)}")
    appendLine("• Gross Margin: ${rs(report.grossMarginPaise)} (${String.format(Locale.US, "%.1f", report.grossMarginPercent)}%)")
    appendLine("• Net Profit Estimate: ${rs(report.estimatedNetProfitPaise)}")
  }

  private fun buildInactiveCustomersAnswer(
    shopName: String,
    profiles: List<com.example.data.analytics.CustomerGrowthProfile>,
  ): String = buildString {
    val inactive = profiles.filter { it.segment == CustomerSegment.INACTIVE || it.segment == CustomerSegment.AT_RISK }
    val fmt = SimpleDateFormat("dd MMM yyyy", Locale.US)
    appendLine("Inactive & At-Risk Customers — $shopName")
    appendLine()
    if (profiles.isEmpty()) {
      appendLine("No customer accounts added yet. Add customers in Khata to track repeat behavior.")
    } else if (inactive.isEmpty()) {
      appendLine("No customers are currently flagged inactive (15–30+ days without purchase).")
    } else {
      appendLine("${inactive.size} customer(s) need retention follow-up:")
      inactive.forEachIndexed { idx, p ->
        val lastStr = p.lastPurchaseAt?.let { fmt.format(Date(it)) } ?: "Never ordered via POS"
        val items = p.topPurchasedItems.take(2).joinToString(", ").ifBlank { "No item history yet" }
        appendLine("${idx + 1}. ${p.customer.name} [${p.segment.label}] — Last order: $lastStr (${p.daysSinceLastPurchase ?: 0}d ago) • Usual items: $items")
      }
    }
  }

  private fun buildSupplierDuesAnswer(
    shopName: String,
    suppliers: List<SupplierEntity>,
  ): String = buildString {
    val withDues = suppliers.filter { it.outstandingDuePaise > 0L }.sortedByDescending { it.outstandingDuePaise }
    val totalDues = suppliers.sumOf { it.outstandingDuePaise }
    appendLine("Supplier Outstanding Dues — $shopName")
    appendLine()
    appendLine("Total Payable Across ${suppliers.size} Supplier(s): ${rs(totalDues)}")
    if (withDues.isEmpty()) {
      appendLine("All supplier balances are settled (₹0.00 due).")
    } else {
      withDues.forEachIndexed { idx, s ->
        appendLine("${idx + 1}. ${s.name} (+91 ${s.phone}) — Due: ${rs(s.outstandingDuePaise)} • Terms: ${s.paymentTermsDays} days")
      }
    }
  }

  private fun buildExecutiveOverviewAnswer(
    shopName: String,
    report: com.example.data.analytics.StoreAnalyticsReport,
    products: List<ProductEntity>,
    profiles: List<com.example.data.analytics.CustomerGrowthProfile>,
    suppliers: List<SupplierEntity>,
    payments: List<SalePaymentRecordEntity>,
  ): String = buildString {
    val lowCount = products.count { it.stockQty <= it.reorderLevel }
    val inactiveCount = profiles.count { it.segment == CustomerSegment.INACTIVE || it.segment == CustomerSegment.AT_RISK }
    val suppliersDueCount = suppliers.count { it.outstandingDuePaise > 0L }
    val unverifiedUpi = payments.filter { it.tenderType == "UPI" && it.status == PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name }
    appendLine("Store Analytics Snapshot — $shopName")
    appendLine()
    appendLine("• Today's Net Sales: ${rs(report.dailyRevenuePaise)} (${report.dailyBillCount} bills)")
    appendLine("• Total Net Revenue: ${rs(report.totalNetRevenuePaise)} | Gross Margin: ${rs(report.grossMarginPaise)} | Profit Est.: ${rs(report.estimatedNetProfitPaise)}")
    appendLine("• Low-Stock SKUs: $lowCount / ${products.size} | Slow-Moving: ${report.slowMovingProducts.size}")
    appendLine("• Khata Receivable: ${rs(report.outstandingCustomerBalancesPaise)} (${report.overdueCustomers.size} overdue)")
    appendLine("• Supplier Dues: ${rs(report.supplierDuesPaise)} ($suppliersDueCount supplier(s))")
    if (unverifiedUpi.isNotEmpty()) {
      appendLine("• Unverified UPI QR Payments: ${unverifiedUpi.size} (${rs(unverifiedUpi.sumOf { it.amountPaise })})")
    }
    appendLine("• Inactive/At-Risk Customers: $inactiveCount / ${profiles.size}")
    appendLine("• Stock Valuation: Cost ${rs(report.inventoryCostValuationPaise)} | Retail ${rs(report.inventoryRetailValuationPaise)}")
  }

  private fun containsAny(text: String, vararg terms: String): Boolean = terms.any { it in text }

  private fun rs(paise: Long): String {
    val bd = BigDecimal(paise).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
    return "₹${bd.toPlainString()}"
  }
}
