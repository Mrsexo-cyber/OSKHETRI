package com.example.data.repository

import com.example.core.i18n.AppLanguage
import com.example.core.security.IdGenerator
import com.example.core.security.TenantAuthorizationGuard
import com.example.data.local.ApprovalActionType
import com.example.data.local.ApprovalRequestEntity
import com.example.data.local.ApprovalStatus
import com.example.data.local.AuditEventEntity
import com.example.data.local.AuthDao
import com.example.data.local.Part4NetworkGovernanceDao
import com.example.data.local.PermissionKey
import com.example.data.local.PosKhataDao
import com.example.data.local.PurchaseSupplierDao
import com.example.data.local.RbacShopDao
import com.example.data.local.RoleCode
import com.example.data.local.SaleBillEntity
import com.example.data.local.ShopMembershipView
import com.example.data.local.TenantOperationsDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull

import com.example.core.money.KiranaMoney
import com.example.data.local.BranchApprovalStatus
import com.example.data.local.ShopEntity
import com.example.data.local.StockBatchEntity
import com.example.data.local.TransactionType

data class StoreSummaryReport(
  val shopId: String,
  val shopName: String,
  val shopCode: String,
  val city: String,
  val state: String,
  val branchStatus: String,
  val isPrimaryBranch: Boolean,
  val roleName: String,
  val netSalesPaise: Long,
  val billCount: Int,
  val khataReceivablePaise: Long,
  val supplierDuesPaise: Long,
  val stockCostValuationPaise: Long,
  val pendingApprovalCount: Int,
)

data class BranchDetailedReport(
  val summary: StoreSummaryReport,
  val grossSalesPaise: Long,
  val returnsPaise: Long,
  val estimatedCogsPaise: Long,
  val grossMarginPaise: Long,
  val grossMarginBps: Int,
  val expensesPaise: Long,
  val estimatedNetProfitPaise: Long,
  val retailStockValuationPaise: Long,
  val lowStockCount: Int,
  val pendingApprovals: List<ApprovalRequestEntity>,
)

data class ConsolidatedOwnerDashboard(
  val totalStores: Int,
  val totalNetSalesPaise: Long,
  val totalBills: Int,
  val totalKhataReceivablePaise: Long,
  val totalSupplierDuesPaise: Long,
  val totalStockValuationPaise: Long,
  val totalPendingApprovals: Int,
  val storeReports: List<StoreSummaryReport>,
)

data class StaffSalesRow(
  val userId: String,
  val staffName: String,
  val roleName: String,
  val preferredLanguage: AppLanguage,
  val billCount: Int,
  val totalSalesPaise: Long,
  val averageBillPaise: Long,
)

class MultiStoreGovernanceRepository(
  private val authDao: AuthDao,
  private val rbacDao: RbacShopDao,
  private val tenantDao: TenantOperationsDao,
  private val posKhataDao: PosKhataDao,
  private val purchaseDao: PurchaseSupplierDao,
  private val part4Dao: Part4NetworkGovernanceDao,
  private val guard: TenantAuthorizationGuard,
) {
  fun observeApprovals(shopId: String): Flow<List<ApprovalRequestEntity>> = part4Dao.observeApprovalsForShop(shopId)

  suspend fun buildConsolidatedDashboard(memberships: List<ShopMembershipView>): ConsolidatedOwnerDashboard {
    val reports = memberships.map { m ->
      val shop = rbacDao.findShopById(m.shopId)
      val bills = posKhataDao.getSaleBillsSnapshot(m.shopId)
      val customers = tenantDao.getCustomersSnapshot(m.shopId)
      val suppliers = purchaseDao.getSuppliersSnapshot(m.shopId)
      val products = tenantDao.getProductsSnapshot(m.shopId)
      val pendingApprovalsCount = part4Dao.countPendingApprovals(m.shopId)

      val netSales = bills.sumOf { (it.grandTotalPaise - it.returnedPaise).coerceAtLeast(0L) }
      val khataDue = customers.sumOf { it.khataBalancePaise }
      val supplierDue = suppliers.sumOf { it.outstandingDuePaise }
      val stockVal = products.sumOf { p ->
        val qtyMilli = KiranaMoney.doubleToMilli(p.stockQty.coerceAtLeast(0.0))
        KiranaMoney.lineGrossPaise(p.purchaseCostPaise.coerceAtLeast(0L), qtyMilli)
      }

      StoreSummaryReport(
        shopId = m.shopId,
        shopName = shop?.name ?: m.shopName,
        shopCode = shop?.shopCode ?: m.shopCode,
        city = shop?.city ?: m.city,
        state = shop?.state ?: m.state,
        branchStatus = shop?.branchStatus ?: BranchApprovalStatus.APPROVED.name,
        isPrimaryBranch = shop?.isPrimaryBranch ?: true,
        roleName = m.roleName,
        netSalesPaise = netSales,
        billCount = bills.size,
        khataReceivablePaise = khataDue,
        supplierDuesPaise = supplierDue,
        stockCostValuationPaise = stockVal,
        pendingApprovalCount = pendingApprovalsCount,
      )
    }
    return ConsolidatedOwnerDashboard(
      totalStores = reports.size,
      totalNetSalesPaise = reports.sumOf { it.netSalesPaise },
      totalBills = reports.sumOf { it.billCount },
      totalKhataReceivablePaise = reports.sumOf { it.khataReceivablePaise },
      totalSupplierDuesPaise = reports.sumOf { it.supplierDuesPaise },
      totalStockValuationPaise = reports.sumOf { it.stockCostValuationPaise },
      totalPendingApprovals = reports.sumOf { it.pendingApprovalCount },
      storeReports = reports,
    )
  }

  suspend fun buildBranchDetailedReport(
    actorUserId: String,
    shopId: String,
    roleName: String,
  ): Result<BranchDetailedReport> = runCatching {
    guard.authorize(actorUserId, shopId, PermissionKey.ANALYTICS_READ)
    val shop = rbacDao.findShopById(shopId) ?: throw IllegalStateException("Store not found.")
    val bills = posKhataDao.getSaleBillsSnapshot(shopId)
    val customers = tenantDao.getCustomersSnapshot(shopId)
    val suppliers = purchaseDao.getSuppliersSnapshot(shopId)
    val products = tenantDao.getProductsSnapshot(shopId)
    val txs = tenantDao.getTransactionsSnapshot(shopId)
    val allApprovals = part4Dao.observeApprovalsForShop(shopId).firstOrNull().orEmpty()
    val pendingApprovalItems = allApprovals.filter { it.status == ApprovalStatus.PENDING.name }
    val pendingApprovals = pendingApprovalItems.size.coerceAtLeast(part4Dao.countPendingApprovals(shopId))

    val grossSales = bills.sumOf { it.grandTotalPaise }
    val returns = bills.sumOf { it.returnedPaise }
    val netSales = (grossSales - returns).coerceAtLeast(0L)
    val cogs = bills.sumOf { b ->
      val ratioBps = if (b.grandTotalPaise > 0L) {
        ((b.grandTotalPaise - b.returnedPaise).coerceAtLeast(0L) * 10_000L / b.grandTotalPaise).coerceIn(0L, 10_000L)
      } else 0L
      val items = posKhataDao.getBillItems(shopId, b.id)
      val billCost = items.sumOf { KiranaMoney.lineGrossPaise(it.purchaseCostPaise, it.qtyMilli) }
      (billCost * ratioBps) / 10_000L
    }
    val grossMargin = netSales - cogs
    val marginBps = if (netSales > 0L) ((grossMargin * 10_000L) / netSales).toInt() else 0
    val expenses = txs.filter { it.txType == TransactionType.EXPENSE.name }.sumOf { it.amountPaise }
    val stockCostVal = products.sumOf { p ->
      KiranaMoney.lineGrossPaise(p.purchaseCostPaise.coerceAtLeast(0L), KiranaMoney.doubleToMilli(p.stockQty.coerceAtLeast(0.0)))
    }
    val retailVal = products.sumOf { p ->
      KiranaMoney.lineGrossPaise(p.sellingPricePaise.coerceAtLeast(0L), KiranaMoney.doubleToMilli(p.stockQty.coerceAtLeast(0.0)))
    }

    val summary = StoreSummaryReport(
      shopId = shop.id,
      shopName = shop.name,
      shopCode = shop.shopCode,
      city = shop.city,
      state = shop.state,
      branchStatus = shop.branchStatus,
      isPrimaryBranch = shop.isPrimaryBranch,
      roleName = roleName,
      netSalesPaise = netSales,
      billCount = bills.size,
      khataReceivablePaise = customers.sumOf { it.khataBalancePaise },
      supplierDuesPaise = suppliers.sumOf { it.outstandingDuePaise },
      stockCostValuationPaise = stockCostVal,
      pendingApprovalCount = pendingApprovals,
    )
    BranchDetailedReport(
      summary = summary,
      grossSalesPaise = grossSales,
      returnsPaise = returns,
      estimatedCogsPaise = cogs,
      grossMarginPaise = grossMargin,
      grossMarginBps = marginBps,
      expensesPaise = expenses,
      estimatedNetProfitPaise = grossMargin - expenses,
      retailStockValuationPaise = retailVal,
      lowStockCount = products.count { it.stockQty <= it.reorderLevel },
      pendingApprovals = pendingApprovalItems,
    )
  }

  suspend fun updateBranchApprovalStatus(
    actorUserId: String,
    shopId: String,
    nextStatus: BranchApprovalStatus,
    notes: String = "",
  ): Result<ShopEntity> = runCatching {
    val authCtx = guard.authorize(actorUserId, shopId, PermissionKey.SHOP_MANAGE)
    if (authCtx.roleCode != RoleCode.OWNER) {
      throw SecurityException("Only the Store Owner can approve or suspend branches.")
    }
    val shop = rbacDao.findShopById(shopId) ?: throw IllegalStateException("Store not found.")
    val now = System.currentTimeMillis()
    val updated = shop.copy(branchStatus = nextStatus.name, updatedAt = now)
    rbacDao.updateShop(updated)
    tenantDao.insertAuditEvent(
      AuditEventEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        actorUserId = actorUserId,
        action = "BRANCH_STATUS_${nextStatus.name}",
        entityType = "shop",
        entityId = shopId,
        summary = "Branch ${shop.name} status set to ${nextStatus.label}${if (notes.isNotBlank()) ": $notes" else ""}",
        createdAt = now,
      ),
    )
    updated
  }

  fun computeStaffSales(
    staff: List<ShopMembershipView>,
    saleBills: List<SaleBillEntity>,
  ): List<StaffSalesRow> {
    val grouped = saleBills.groupBy { it.actorUserId }
    return staff.map { member ->
      val bills = grouped[member.userId].orEmpty()
      val netTotal = bills.sumOf { (it.grandTotalPaise - it.returnedPaise).coerceAtLeast(0L) }
      val avg = if (bills.isEmpty()) 0L else netTotal / bills.size
      StaffSalesRow(
        userId = member.userId,
        staffName = member.userName,
        roleName = member.roleName,
        preferredLanguage = AppLanguage.fromCode(member.userPreferredLanguage),
        billCount = bills.size,
        totalSalesPaise = netTotal,
        averageBillPaise = avg,
      )
    }.sortedByDescending { it.totalSalesPaise }
  }

  suspend fun updateStaffLanguagePreference(
    actorUserId: String,
    shopId: String,
    targetUserId: String,
    language: AppLanguage,
  ): Result<Unit> = runCatching {
    if (actorUserId != targetUserId) {
      guard.authorize(actorUserId, shopId, PermissionKey.STAFF_MANAGE)
    } else {
      guard.authorize(actorUserId, shopId)
    }
    val now = System.currentTimeMillis()
    authDao.updateUserPreferredLanguage(targetUserId, language.code, now)
    tenantDao.insertAuditEvent(
      AuditEventEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        actorUserId = actorUserId,
        action = "STAFF_LANGUAGE_UPDATED",
        entityType = "user",
        entityId = targetUserId,
        summary = "Set language preference to ${language.englishName} (${language.code})",
        createdAt = now,
      ),
    )
  }

  fun permissionsForRole(roleCode: RoleCode): List<PermissionKey> = when (roleCode) {
    RoleCode.OWNER -> PermissionKey.entries.toList()
    RoleCode.MANAGER -> listOf(
      PermissionKey.BILLING_CREATE,
      PermissionKey.KHATA_WRITE,
      PermissionKey.INVENTORY_WRITE,
      PermissionKey.PURCHASES_WRITE,
      PermissionKey.EXPENSES_WRITE,
      PermissionKey.ANALYTICS_READ,
      PermissionKey.AUDIT_READ,
      PermissionKey.BACKUP_EXPORT,
    )
    RoleCode.CASHIER -> listOf(
      PermissionKey.BILLING_CREATE,
      PermissionKey.KHATA_WRITE,
    )
  }

  suspend fun submitApprovalRequest(
    actorUserId: String,
    shopId: String,
    actionType: ApprovalActionType,
    summary: String,
    amountPaise: Long = 0L,
    entityId: String? = null,
  ): Result<ApprovalRequestEntity> = runCatching {
    guard.authorize(actorUserId, shopId)
    val cleanSummary = summary.trim()
    require(cleanSummary.length >= 4) { "Enter approval details." }
    val actor = authDao.findUserById(actorUserId)
    val now = System.currentTimeMillis()
    val req = ApprovalRequestEntity(
      id = IdGenerator.newUuid(),
      shopId = shopId,
      requestedByUserId = actorUserId,
      requestedByName = actor?.fullName ?: "Store Staff",
      actionType = actionType.name,
      entityId = entityId,
      summary = cleanSummary,
      amountPaise = amountPaise.coerceAtLeast(0L),
      status = ApprovalStatus.PENDING.name,
      createdAt = now,
    )
    part4Dao.upsertApproval(req)
    tenantDao.insertAuditEvent(
      AuditEventEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        actorUserId = actorUserId,
        action = "APPROVAL_REQUESTED",
        entityType = "approval_request",
        entityId = req.id,
        summary = "Requested ${actionType.label}: $cleanSummary",
        createdAt = now,
      ),
    )
    req
  }

  suspend fun reviewApprovalRequest(
    reviewerUserId: String,
    shopId: String,
    approvalId: String,
    approve: Boolean,
    reviewNotes: String = "",
  ): Result<ApprovalRequestEntity> = runCatching {
    val authCtx = guard.authorize(reviewerUserId, shopId, PermissionKey.AUDIT_READ)
    if (authCtx.roleCode == RoleCode.CASHIER) {
      throw SecurityException("Cashiers cannot approve or reject governance requests.")
    }
    val existing = part4Dao.findApproval(shopId, approvalId)
      ?: throw IllegalArgumentException("Approval request not found.")
    require(existing.status == ApprovalStatus.PENDING.name) { "Approval request already reviewed." }
    val now = System.currentTimeMillis()
    val updated = existing.copy(
      status = if (approve) ApprovalStatus.APPROVED.name else ApprovalStatus.REJECTED.name,
      reviewedByUserId = reviewerUserId,
      reviewNotes = reviewNotes.trim(),
      reviewedAt = now,
    )
    part4Dao.upsertApproval(updated)
    tenantDao.insertAuditEvent(
      AuditEventEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        actorUserId = reviewerUserId,
        action = if (approve) "APPROVAL_GRANTED" else "APPROVAL_REJECTED",
        entityType = "approval_request",
        entityId = updated.id,
        summary = "${updated.actionType}: ${updated.summary} -> ${updated.status}",
        createdAt = now,
      ),
    )
    updated
  }
}
