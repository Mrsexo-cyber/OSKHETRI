package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.example.data.local.SyncStatus
import com.example.data.local.TransactionType
import com.example.ui.components.OskhetriButton
import com.example.ui.components.OskhetriButtonVariant
import com.example.ui.components.OskhetriCard
import com.example.ui.components.OskhetriDataTable
import com.example.ui.components.OskhetriEmptyState
import com.example.ui.components.OskhetriMetricTile
import com.example.ui.components.OskhetriStatusBadge
import com.example.ui.components.OskhetriTextField
import com.example.ui.components.TableColumn
import com.example.ui.components.formatInr
import com.example.ui.components.formatTimestamp
import com.example.ui.navigation.OskhetriRoute
import com.example.ui.theme.LayoutWidthClass
import com.example.ui.theme.LocalOskhetriTokens
import com.example.ui.theme.OskhetriColors
import com.example.ui.viewmodel.TenantWorkspaceData

@Composable
fun HomeScreen(
  workspaceData: TenantWorkspaceData,
  isOnline: Boolean,
  onNavigate: (OskhetriRoute) -> Unit,
  onSyncNow: () -> Unit,
) {
  val tokens = LocalOskhetriTokens.current
  val netBillSales = workspaceData.saleBills.sumOf { (it.grandTotalPaise - it.returnedPaise).coerceAtLeast(0L) }
    .coerceAtLeast(workspaceData.transactions.filter { it.txType == TransactionType.SALE.name }.sumOf { it.amountPaise })
  val khataReceivable = workspaceData.customers.sumOf { it.khataBalancePaise }
  val now = System.currentTimeMillis()
  val overdueCount = workspaceData.customers.count { it.khataBalancePaise > 0L && it.dueDateMillis != null && it.dueDateMillis < now }
  val pendingSync = workspaceData.syncQueue.count {
    it.status == SyncStatus.PENDING.name || it.status == SyncStatus.FAILED.name || it.status == SyncStatus.CONFLICT.name
  }

  Column(
    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(tokens.spaceLg),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column {
        Text(
          text = workspaceData.activeShop?.name ?: "Kirana Workspace",
          style = MaterialTheme.typography.headlineSmall,
        )
        Text(
          text = "Store Code: ${workspaceData.activeShop?.shopCode ?: "--"} • ${workspaceData.activeShop?.city ?: ""}",
          style = MaterialTheme.typography.bodySmall,
          color = OskhetriColors.NeutralGrey,
        )
      }
      OskhetriStatusBadge(
        text = workspaceData.activeMembership?.roleName ?: "Owner",
        highlighted = true,
      )
    }

    val isWide = tokens.widthClass != LayoutWidthClass.COMPACT
    if (isWide) {
      Row(horizontalArrangement = Arrangement.spacedBy(tokens.spaceMd)) {
        OskhetriMetricTile(
          label = "COUNTER SALES",
          value = formatInr(netBillSales),
          caption = "${workspaceData.saleBills.size} POS bill(s)",
          icon = Icons.Outlined.ReceiptLong,
          modifier = Modifier.weight(1f),
          accent = true,
        )
        OskhetriMetricTile(
          label = "KHATA RECEIVABLE",
          value = formatInr(khataReceivable),
          caption = "${workspaceData.customers.size} accts • $overdueCount overdue",
          icon = Icons.Outlined.Book,
          modifier = Modifier.weight(1f),
        )
        OskhetriMetricTile(
          label = "ACTIVE SKUS",
          value = workspaceData.products.size.toString(),
          caption = "${workspaceData.products.count { it.stockQty <= it.reorderLevel }} low stock",
          icon = Icons.Outlined.Inventory2,
          modifier = Modifier.weight(1f),
        )
        OskhetriMetricTile(
          label = "OFFLINE QUEUE",
          value = pendingSync.toString(),
          caption = if (isOnline) "Ready to sync" else "Queued offline",
          icon = Icons.Outlined.CloudSync,
          modifier = Modifier.weight(1f),
          accent = pendingSync == 0,
        )
      }
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(tokens.spaceMd)) {
        Row(horizontalArrangement = Arrangement.spacedBy(tokens.spaceMd)) {
          OskhetriMetricTile(
            label = "COUNTER SALES",
            value = formatInr(netBillSales),
            caption = "${workspaceData.saleBills.size} POS bill(s)",
            icon = Icons.Outlined.ReceiptLong,
            modifier = Modifier.weight(1f),
            accent = true,
          )
          OskhetriMetricTile(
            label = "KHATA DUE",
            value = formatInr(khataReceivable),
            caption = "$overdueCount overdue",
            icon = Icons.Outlined.Book,
            modifier = Modifier.weight(1f),
          )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(tokens.spaceMd)) {
          OskhetriMetricTile(
            label = "PRODUCTS",
            value = workspaceData.products.size.toString(),
            caption = "${workspaceData.products.count { it.stockQty <= it.reorderLevel }} low stock",
            icon = Icons.Outlined.ShoppingBag,
            modifier = Modifier.weight(1f),
          )
          OskhetriMetricTile(
            label = "SYNC QUEUE",
            value = pendingSync.toString(),
            caption = if (isOnline) "Online" else "Offline",
            icon = Icons.Outlined.CloudSync,
            modifier = Modifier.weight(1f),
          )
        }
      }
    }

    OskhetriCard {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text("Quick Counter Actions", style = MaterialTheme.typography.titleMedium)
          Text(
            "Jump directly into POS billing, Khata ledger, catalog, purchases, or queue sync.",
            style = MaterialTheme.typography.bodySmall,
            color = OskhetriColors.NeutralGrey,
          )
        }
        OskhetriButton(
          text = "Sync Queue",
          onClick = onSyncNow,
          variant = OskhetriButtonVariant.OUTLINE,
          leadingIcon = Icons.Outlined.CloudSync,
          testTag = "home_sync_button",
        )
      }
      Spacer(Modifier.height(12.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OskhetriButton(
          text = "POS Bill",
          onClick = { onNavigate(OskhetriRoute.BILLING) },
          modifier = Modifier.weight(1f),
          testTag = "home_quick_billing",
        )
        OskhetriButton(
          text = "Add Product",
          onClick = { onNavigate(OskhetriRoute.PRODUCTS) },
          variant = OskhetriButtonVariant.SECONDARY,
          modifier = Modifier.weight(1f),
          testTag = "home_quick_products",
        )
      }
      Spacer(Modifier.height(8.dp))
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OskhetriButton(
          text = "Digital Khata",
          onClick = { onNavigate(OskhetriRoute.KHATA) },
          variant = OskhetriButtonVariant.OUTLINE,
          modifier = Modifier.weight(1f),
        )
        OskhetriButton(
          text = "Purchases",
          onClick = { onNavigate(OskhetriRoute.PURCHASES) },
          variant = OskhetriButtonVariant.OUTLINE,
          modifier = Modifier.weight(1f),
        )
      }
    }

    if (workspaceData.auditEvents.isEmpty()) {
      OskhetriEmptyState(
        title = "No audit events yet",
        subtitle = "Store sign-ins, POS sales, Khata entries, stock movements, and purchases appear here.",
        icon = Icons.Outlined.Storefront,
      )
    } else {
      var auditQuery by rememberSaveable { mutableStateOf("") }
      var auditCategory by rememberSaveable { mutableStateOf("ALL") }
      var sortNewestFirst by rememberSaveable { mutableStateOf(true) }
      var visibleLimit by rememberSaveable { mutableIntStateOf(15) }

      val staffById = remember(workspaceData.staff) {
        workspaceData.staff.associateBy { it.userId }
      }
      val shopName = workspaceData.activeShop?.name ?: "Active Store"

      val filteredEvents = remember(
        workspaceData.auditEvents,
        auditQuery,
        auditCategory,
        sortNewestFirst,
        staffById,
      ) {
        val base = workspaceData.auditEvents.filter { ev ->
          val catOk = when (auditCategory) {
            "AUTH" -> ev.entityType in listOf("user", "session", "membership", "shop") ||
              ev.action.contains("ROLE", true) || ev.action.contains("AUTH", true) || ev.action.contains("OTP", true)
            "SALES" -> ev.entityType in listOf("sale_bill", "sale_payment", "customer", "khata_entry") ||
              ev.action.contains("BILL", true) || ev.action.contains("PAYMENT", true)
            "STOCK" -> ev.entityType in listOf("product", "bulk_receiving", "stock_transfer", "purchase_invoice", "price_history", "unit_conversion") ||
              ev.action.contains("STOCK", true) || ev.action.contains("PRICE", true) || ev.action.contains("BULK", true)
            "COMMS" -> ev.entityType in listOf("whatsapp_log", "cash_drawer", "cash_ledger_entry", "subscription")
            else -> true
          }
          val q = auditQuery.trim()
          val actorLabel = staffById[ev.actorUserId]?.userName.orEmpty()
          val queryOk = q.isBlank() ||
            ev.action.contains(q, ignoreCase = true) ||
            ev.summary.contains(q, ignoreCase = true) ||
            actorLabel.contains(q, ignoreCase = true) ||
            ev.entityType.contains(q, ignoreCase = true)
          catOk && queryOk
        }
        if (sortNewestFirst) base.sortedByDescending { it.createdAt } else base.sortedBy { it.createdAt }
      }

      OskhetriCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Store Audit Trail (${filteredEvents.size})", style = MaterialTheme.typography.titleMedium)
            Text("Store: $shopName", style = MaterialTheme.typography.bodySmall, color = OskhetriColors.NeutralGrey)
          }
          OskhetriButton(
            text = if (sortNewestFirst) "Newest First" else "Oldest First",
            onClick = { sortNewestFirst = !sortNewestFirst },
            variant = OskhetriButtonVariant.OUTLINE,
          )
        }
        Spacer(Modifier.height(8.dp))
        OskhetriTextField(
          value = auditQuery,
          onValueChange = { auditQuery = it },
          label = "Search audit action, summary, or staff actor",
        )
        Spacer(Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          val categories = listOf(
            "ALL" to "All",
            "AUTH" to "Auth & RBAC",
            "SALES" to "POS & Payments",
            "STOCK" to "Stock & Pricing",
            "COMMS" to "Cash & Comms",
          )
          items(categories) { (key, label) ->
            FilterChip(
              selected = auditCategory == key,
              onClick = {
                auditCategory = key
                visibleLimit = 15
              },
              label = { Text(label) },
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = OskhetriColors.EmeraldSubtle,
                selectedLabelColor = OskhetriColors.Emerald,
              ),
            )
          }
        }
        Spacer(Modifier.height(8.dp))
        if (filteredEvents.isEmpty()) {
          Text("No audit entries match current filter.", style = MaterialTheme.typography.bodySmall, color = OskhetriColors.NeutralGrey)
        } else {
          val pageRows = filteredEvents.take(visibleLimit)
          OskhetriDataTable(
            columns = listOf(
              TableColumn("Timestamp", 1.1f),
              TableColumn("Event", 1.1f),
              TableColumn("Actor • Store", 1.1f),
              TableColumn("Summary", 1.8f),
            ),
            rows = pageRows,
            rowCells = { ev ->
              val member = staffById[ev.actorUserId]
              val actorName = member?.let { "${it.userName} (${it.roleName})" }
                ?: ev.actorUserId?.takeIf { it.isNotBlank() }?.take(8) ?: "System"
              listOf(
                formatTimestamp(ev.createdAt),
                ev.action.replace('_', ' '),
                "$actorName • $shopName",
                ev.summary,
              )
            },
          )
          if (filteredEvents.size > pageRows.size) {
            Spacer(Modifier.height(8.dp))
            OskhetriButton(
              text = "Load More (${filteredEvents.size - pageRows.size} remaining)",
              onClick = { visibleLimit += 15 },
              variant = OskhetriButtonVariant.OUTLINE,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }
      }
    }
  }
}
