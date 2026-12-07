package com.example.ui.screens.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Approval
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Store
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.core.i18n.LocalOskhetriCopy
import com.example.core.money.KiranaMoney
import com.example.data.local.ApprovalActionType
import com.example.data.local.ApprovalStatus
import com.example.data.local.BranchApprovalStatus
import com.example.data.local.RoleCode
import com.example.data.repository.BranchDetailedReport
import com.example.data.repository.ConsolidatedOwnerDashboard
import kotlinx.coroutines.launch
import com.example.ui.components.OskhetriButton
import com.example.ui.components.OskhetriButtonVariant
import com.example.ui.components.OskhetriCard
import com.example.ui.components.OskhetriDataTable
import com.example.ui.components.OskhetriDialog
import com.example.ui.components.OskhetriEmptyState
import com.example.ui.components.OskhetriMetricTile
import com.example.ui.components.OskhetriStatusBadge
import com.example.ui.components.OskhetriTextField
import com.example.ui.components.TableColumn
import com.example.ui.components.formatInr
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.OskhetriColors
import com.example.ui.viewmodel.TenantWorkspaceData

import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider

@Composable
fun MultiStoreGovernanceScreen(
  workspaceData: TenantWorkspaceData,
  consolidatedDashboard: ConsolidatedOwnerDashboard,
  onSwitchShop: (String) -> Unit,
  onCreateShop: (
    name: String,
    city: String,
    state: String,
    gstin: String,
    upiId: String,
    altUpiId: String,
    upiMerchantName: String,
    requiresApproval: Boolean,
  ) -> Unit,
  onLoadBranchDetailedReport: suspend (shopId: String, roleName: String) -> Result<BranchDetailedReport>,
  onUpdateBranchStatus: (shopId: String, nextStatus: BranchApprovalStatus, notes: String) -> Unit,
  onSubmitApproval: (ApprovalActionType, String, String) -> Unit,
  onReviewApproval: (approvalId: String, approve: Boolean, notes: String) -> Unit,
  onNavigateToInventory: () -> Unit,
  onShowNotice: (String, com.example.ui.components.NoticeTone) -> Unit,
) {
  val copy = LocalOskhetriCopy.current
  val scope = rememberCoroutineScope()
  var activeTab by rememberSaveable { mutableStateOf("OVERVIEW") }
  var showCreateDialog by remember { mutableStateOf(false) }
  var showApprovalDialog by remember { mutableStateOf(false) }
  var detailedReport by remember { mutableStateOf<BranchDetailedReport?>(null) }

  var name by remember { mutableStateOf("") }
  var city by remember { mutableStateOf("") }
  var stateName by remember { mutableStateOf("") }
  var gstin by remember { mutableStateOf("") }
  var upiId by remember { mutableStateOf("") }
  var altUpiId by remember { mutableStateOf("") }
  var upiMerchantName by remember { mutableStateOf("") }
  var requiresApproval by remember { mutableStateOf(false) }

  val isOwner = workspaceData.activeMembership?.roleCode == RoleCode.OWNER.name
  val canReview = workspaceData.activeMembership?.roleCode != RoleCode.CASHIER.name
  val pendingApprovals = workspaceData.approvals.count { it.status == ApprovalStatus.PENDING.name }

  Column(
    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(Modifier.weight(1f)) {
        Text(copy.navMultiStore, style = MaterialTheme.typography.titleLarge)
        Text("Consolidated owner cockpit, branch reports & governance approvals", style = MaterialTheme.typography.bodySmall, color = OskhetriColors.NeutralGrey)
      }
      OskhetriButton(
        text = "New Branch",
        onClick = { showCreateDialog = true },
        leadingIcon = Icons.Outlined.Add,
        testTag = "multistore_create_branch_button",
      )
    }

    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      val tabs = listOf(
        "OVERVIEW" to "Owner Dashboard (${consolidatedDashboard.totalStores})",
        "APPROVALS" to "Approvals ($pendingApprovals)",
        "TRANSFERS" to "Inter-Store Transfers (${workspaceData.transfers.size})",
      )
      items(tabs) { (key, lbl) ->
        FilterChip(
          selected = activeTab == key,
          onClick = { activeTab = key },
          label = { Text(lbl) },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = OskhetriColors.EmeraldSubtle,
            selectedLabelColor = OskhetriColors.Emerald,
          ),
        )
      }
    }

    when (activeTab) {
      "OVERVIEW" -> {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          OskhetriMetricTile(
            label = "ALL-STORE SALES",
            value = formatInr(consolidatedDashboard.totalNetSalesPaise),
            caption = "${consolidatedDashboard.totalBills} bills across ${consolidatedDashboard.totalStores} store(s)",
            icon = Icons.Outlined.Store,
            modifier = Modifier.weight(1f),
            accent = true,
          )
          OskhetriMetricTile(
            label = "KHATA & STOCK",
            value = formatInr(consolidatedDashboard.totalStockValuationPaise),
            caption = "Khata due: ${formatInr(consolidatedDashboard.totalKhataReceivablePaise)}",
            icon = Icons.Outlined.SwapHoriz,
            modifier = Modifier.weight(1f),
          )
        }

        if (consolidatedDashboard.storeReports.isNotEmpty()) {
          OskhetriCard {
            Text("Individual Store Reports", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OskhetriDataTable(
              columns = listOf(
                TableColumn("Store", 1.3f),
                TableColumn("Net Sales", 1.0f),
                TableColumn("Khata Due", 1.0f),
                TableColumn("Stock Val", 1.0f),
              ),
              rows = consolidatedDashboard.storeReports,
              rowCells = { r ->
                listOf(
                  "${r.shopName} (${r.shopCode})",
                  formatInr(r.netSalesPaise),
                  formatInr(r.khataReceivablePaise),
                  formatInr(r.stockCostValuationPaise),
                )
              },
            )
          }
        }

        workspaceData.memberships.forEach { membership ->
          val isActive = membership.shopId == workspaceData.activeShop?.id
          val report = consolidatedDashboard.storeReports.firstOrNull { it.shopId == membership.shopId }
          val branchStatus = report?.branchStatus ?: BranchApprovalStatus.APPROVED.name
          val isPrimary = report?.isPrimaryBranch ?: true
          OskhetriCard {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                  Text(membership.shopName, style = MaterialTheme.typography.titleMedium)
                  OskhetriStatusBadge(
                    text = branchStatus.replace('_', ' '),
                    highlighted = branchStatus == BranchApprovalStatus.APPROVED.name,
                  )
                }
                Text(
                  "${membership.shopCode} • ${membership.city}, ${membership.state} • Role: ${membership.roleName}",
                  style = MaterialTheme.typography.bodySmall,
                  color = OskhetriColors.NeutralGrey,
                )
              }
              if (isActive) {
                OskhetriStatusBadge(text = "ACTIVE", highlighted = true)
              } else {
                OskhetriButton(
                  text = "Switch",
                  onClick = { onSwitchShop(membership.shopId) },
                  variant = OskhetriButtonVariant.OUTLINE,
                  testTag = "switch_shop_${membership.shopCode}",
                )
              }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OskhetriButton(
                text = "Branch Report",
                onClick = {
                  scope.launch {
                    onLoadBranchDetailedReport(membership.shopId, membership.roleName)
                      .onSuccess { detailedReport = it }
                      .onFailure { onShowNotice(it.message ?: "Access denied.", com.example.ui.components.NoticeTone.ERROR) }
                  }
                },
                variant = OskhetriButtonVariant.OUTLINE,
                modifier = Modifier.weight(1f),
              )
              if (isOwner && branchStatus != BranchApprovalStatus.APPROVED.name) {
                OskhetriButton(
                  text = "Approve Branch",
                  onClick = { onUpdateBranchStatus(membership.shopId, BranchApprovalStatus.APPROVED, "Approved by Owner") },
                  modifier = Modifier.weight(1f),
                )
              } else if (isOwner && !isPrimary && branchStatus == BranchApprovalStatus.APPROVED.name) {
                OskhetriButton(
                  text = "Suspend",
                  onClick = { onUpdateBranchStatus(membership.shopId, BranchApprovalStatus.SUSPENDED, "Suspended by Owner") },
                  variant = OskhetriButtonVariant.SECONDARY,
                )
              }
            }
          }
        }
      }

      "APPROVALS" -> {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Text("Approval Workflows", style = MaterialTheme.typography.titleMedium)
          OskhetriButton(
            text = "Request Approval",
            onClick = { showApprovalDialog = true },
            leadingIcon = Icons.Outlined.Approval,
            testTag = "request_approval_button",
          )
        }
        if (workspaceData.approvals.isEmpty()) {
          OskhetriEmptyState(
            title = "No governance approvals yet",
            subtitle = "Submit sensitive stock adjustments, high-value discounts, or payouts for Owner/Manager sign-off.",
            icon = Icons.Outlined.Approval,
          )
        } else {
          workspaceData.approvals.forEach { req ->
            val pending = req.status == ApprovalStatus.PENDING.name
            OskhetriCard {
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                  Text(req.actionType.replace('_', ' '), style = MaterialTheme.typography.titleSmall)
                  Text(req.summary, style = MaterialTheme.typography.bodyMedium)
                  Text(
                    "By ${req.requestedByName} • Amount: ${formatInr(req.amountPaise)} • ${formatTimestamp(req.createdAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OskhetriColors.NeutralGrey,
                  )
                }
                OskhetriStatusBadge(
                  text = req.status,
                  highlighted = req.status == ApprovalStatus.APPROVED.name,
                )
              }
              if (pending && canReview) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  OskhetriButton(
                    text = "Approve",
                    onClick = { onReviewApproval(req.id, true, "Approved by store supervisor") },
                    leadingIcon = Icons.Outlined.CheckCircleOutline,
                    modifier = Modifier.weight(1f),
                    testTag = "approve_governance_${req.id}",
                  )
                  OskhetriButton(
                    text = "Reject",
                    onClick = { onReviewApproval(req.id, false, "Rejected by supervisor") },
                    leadingIcon = Icons.Outlined.Close,
                    variant = OskhetriButtonVariant.OUTLINE,
                    modifier = Modifier.weight(1f),
                  )
                }
              }
            }
          }
        }
      }

      "TRANSFERS" -> {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Text("Inter-Store Stock Transfers", style = MaterialTheme.typography.titleMedium)
          OskhetriButton(
            text = "New Transfer",
            onClick = onNavigateToInventory,
            variant = OskhetriButtonVariant.OUTLINE,
          )
        }
        if (workspaceData.transfers.isEmpty()) {
          OskhetriEmptyState(
            title = "No inter-store stock transfers yet",
            subtitle = "Use Inventory Transfers to balance fast-moving stock between your store branches.",
            icon = Icons.Outlined.SwapHoriz,
          )
        } else {
          workspaceData.transfers.forEach { tr ->
            OskhetriCard {
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                  Text("${tr.productName} (${tr.referenceNumber})", style = MaterialTheme.typography.titleSmall)
                  Text(
                    "${KiranaMoney.formatMilli(tr.qtyMilli, "pcs")} • ${formatTimestamp(tr.createdAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = OskhetriColors.NeutralGrey,
                  )
                }
                OskhetriStatusBadge(text = tr.status, highlighted = true)
              }
            }
          }
        }
      }
    }
  }

  if (showCreateDialog) {
    OskhetriDialog(
      title = "Create Additional Kirana Branch",
      onDismiss = { showCreateDialog = false },
      confirmLabel = "Create Store",
      onConfirm = {
        onCreateShop(name, city, stateName, gstin, upiId, altUpiId, upiMerchantName, requiresApproval)
        name = ""
        altUpiId = ""
        upiMerchantName = ""
        showCreateDialog = false
      },
    ) {
      Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OskhetriTextField(value = name, onValueChange = { name = it }, label = "Branch Name")
        OskhetriTextField(value = city, onValueChange = { city = it }, label = "City")
        OskhetriTextField(value = stateName, onValueChange = { stateName = it }, label = "State")
        OskhetriTextField(value = gstin, onValueChange = { gstin = it }, label = "GSTIN (optional)")
        OskhetriTextField(value = upiMerchantName, onValueChange = { upiMerchantName = it }, label = "UPI Merchant Name (optional)")
        OskhetriTextField(value = upiId, onValueChange = { upiId = it }, label = "Primary Branch UPI ID (optional)")
        OskhetriTextField(value = altUpiId, onValueChange = { altUpiId = it }, label = "Alternative UPI ID (optional)")
        Row(verticalAlignment = Alignment.CenterVertically) {
          Checkbox(checked = requiresApproval, onCheckedChange = { requiresApproval = it })
          Text("Create as Pending Owner Approval", style = MaterialTheme.typography.bodySmall)
        }
      }
    }
  }

  detailedReport?.let { rep ->
    OskhetriDialog(
      title = "Branch Report: ${rep.summary.shopName}",
      onDismiss = { detailedReport = null },
      confirmLabel = "Close",
      onConfirm = { detailedReport = null },
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Code: ${rep.summary.shopCode} • Status: ${rep.summary.branchStatus}", style = MaterialTheme.typography.titleSmall)
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Gross Sales (${rep.summary.billCount} bills)", style = MaterialTheme.typography.bodySmall)
          Text(formatInr(rep.grossSalesPaise), style = MaterialTheme.typography.titleSmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Returns", style = MaterialTheme.typography.bodySmall)
          Text("-${formatInr(rep.returnsPaise)}", style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Net Sales", style = MaterialTheme.typography.bodySmall)
          Text(formatInr(rep.summary.netSalesPaise), style = MaterialTheme.typography.titleSmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Gross Margin (${rep.grossMarginBps / 100.0}%)", style = MaterialTheme.typography.bodySmall)
          Text(formatInr(rep.grossMarginPaise), style = MaterialTheme.typography.titleSmall, color = OskhetriColors.Emerald)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Expenses", style = MaterialTheme.typography.bodySmall)
          Text("-${formatInr(rep.expensesPaise)}", style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Est. Net Profit", style = MaterialTheme.typography.titleSmall)
          Text(formatInr(rep.estimatedNetProfitPaise), style = MaterialTheme.typography.titleSmall, color = OskhetriColors.Emerald)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Khata Receivable", style = MaterialTheme.typography.bodySmall)
          Text(formatInr(rep.summary.khataReceivablePaise), style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Supplier Dues", style = MaterialTheme.typography.bodySmall)
          Text(formatInr(rep.summary.supplierDuesPaise), style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text("Stock (Cost / Retail)", style = MaterialTheme.typography.bodySmall)
          Text("${formatInr(rep.summary.stockCostValuationPaise)} / ${formatInr(rep.retailStockValuationPaise)}", style = MaterialTheme.typography.bodySmall)
        }
        Text(
          "Low Stock SKUs: ${rep.lowStockCount} • Pending Approvals: ${rep.summary.pendingApprovalCount}",
          style = MaterialTheme.typography.labelSmall,
          color = OskhetriColors.NeutralGrey,
        )
      }
    }
  }

  if (showApprovalDialog) {
    SubmitApprovalDialog(
      onDismiss = { showApprovalDialog = false },
      onSubmit = { type, summary, amount ->
        onSubmitApproval(type, summary, amount)
        showApprovalDialog = false
      },
    )
  }
}

@Composable
private fun SubmitApprovalDialog(
  onDismiss: () -> Unit,
  onSubmit: (ApprovalActionType, String, String) -> Unit,
) {
  var selectedType by remember { mutableStateOf(ApprovalActionType.STOCK_TRANSFER) }
  var summary by remember { mutableStateOf("") }
  var amount by remember { mutableStateOf("0") }

  OskhetriDialog(
    title = "Submit Approval Workflow",
    onDismiss = onDismiss,
    confirmLabel = "Submit Request",
    onConfirm = { onSubmit(selectedType, summary, amount) },
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(ApprovalActionType.entries) { type ->
          FilterChip(
            selected = selectedType == type,
            onClick = { selectedType = type },
            label = { Text(type.label) },
          )
        }
      }
      OskhetriTextField(value = summary, onValueChange = { summary = it }, label = "Request Details / Justification")
      OskhetriTextField(
        value = amount,
        onValueChange = { amount = it },
        label = "Value / Impact (₹)",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
      )
    }
  }
}
