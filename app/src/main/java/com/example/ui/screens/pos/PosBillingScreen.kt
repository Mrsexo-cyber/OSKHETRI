package com.example.ui.screens.pos

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.core.compliance.PricingComplianceEngine
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.KiranaTransliterator
import com.example.core.inventory.UnitConversionEngine
import com.example.core.money.DiscountType
import com.example.core.money.KiranaMoney
import com.example.core.money.TaxMode
import com.example.core.payments.UpiQrGenerator
import com.example.core.security.IdGenerator
import com.example.data.local.HeldBillEntity
import com.example.data.local.PaymentLifecycleStatus
import com.example.data.local.ProductEntity
import com.example.data.local.ProductVariantEntity
import com.example.data.local.SaleBillEntity
import com.example.data.local.SaleBillItemEntity
import com.example.data.local.UnitConversionEntity
import com.example.data.repository.CompletedBillResult
import com.example.data.repository.PosCartLineInput
import com.example.data.repository.SplitTenderInput
import com.example.ui.components.CameraBarcodeScannerDialog
import com.example.ui.components.NoticeTone
import com.example.ui.components.OskhetriButton
import com.example.ui.components.OskhetriButtonVariant
import com.example.ui.components.OskhetriCard
import com.example.ui.components.OskhetriDataTable
import com.example.ui.components.OskhetriEmptyState
import com.example.ui.components.OskhetriNotificationBanner
import com.example.ui.components.OskhetriSearchBar
import com.example.ui.components.OskhetriStatusBadge
import com.example.ui.components.OskhetriTextField
import com.example.ui.components.TableColumn
import com.example.ui.components.formatInr
import com.example.ui.theme.OskhetriColors
import com.example.ui.viewmodel.TenantWorkspaceData

@Composable
fun PosBillingScreen(
  workspaceData: TenantWorkspaceData,
  latestCompletedBill: CompletedBillResult?,
  onClearLatestCompletedBill: () -> Unit,
  onCompleteBill: (
    idempotencyKey: String,
    lines: List<PosCartLineInput>,
    paymentMode: String,
    taxMode: TaxMode,
    billDiscountType: DiscountType,
    billDiscountValue: Long,
    customerId: String?,
    cashTenderedPaise: Long,
    khataPortionPaise: Long,
    notes: String,
    resumedHeldBillId: String?,
    splitTenders: List<SplitTenderInput>,
    ageVerified: Boolean,
    upiVpaUsed: String,
    upiTrRef: String,
    onSuccess: (CompletedBillResult) -> Unit,
  ) -> Unit,
  onReconcileSalePayment: (
    paymentRecordId: String,
    confirmed: Boolean,
    upiReference: String,
    notes: String,
  ) -> Unit = { _, _, _, _ -> },
  onRecordAdditionalSalePayment: (
    billId: String,
    tenderType: String,
    amountRupees: String,
    upiVpaUsed: String,
    upiTrRef: String,
  ) -> Unit = { _, _, _, _, _ -> },
  onRefundSalePaymentTender: (
    paymentRecordId: String,
    refundAmountRupees: String,
    reason: String,
  ) -> Unit = { _, _, _ -> },
  onHoldBill: (
    label: String,
    customerId: String?,
    customerName: String,
    taxMode: TaxMode,
    discountType: DiscountType,
    discountValue: Long,
    lines: List<PosCartLineInput>,
    onHeld: () -> Unit,
  ) -> Unit,
  parseHeldLines: (HeldBillEntity) -> List<PosCartLineInput>,
  onDiscardHeldBill: (String) -> Unit,
  onReturnBillItems: (billId: String, Map<String, Long>, refundMode: String, reason: String) -> Unit,
  loadBillItems: suspend (String) -> List<SaleBillItemEntity>,
  onShowNotice: (String, NoticeTone) -> Unit,
) {
  var selectedTab by rememberSaveable { mutableStateOf("POS") }
  var scanInput by rememberSaveable { mutableStateOf("") }
  var productQuery by rememberSaveable { mutableStateOf("") }
  var showCameraScanner by remember { mutableStateOf(false) }
  var showHeldBillsDialog by remember { mutableStateOf(false) }
  var showUpiPreview by remember { mutableStateOf(false) }

  val cartLines = remember { mutableStateListOf<PosCartLineInput>() }
  var activeIdempotencyKey by remember { mutableStateOf(IdGenerator.newUuid()) }
  var resumedHeldBillId by remember { mutableStateOf<String?>(null) }

  var taxMode by rememberSaveable { mutableStateOf(TaxMode.INCLUSIVE) }
  var discountType by rememberSaveable { mutableStateOf(DiscountType.FLAT_PAISE) }
  var discountText by rememberSaveable { mutableStateOf("") }
  var paymentMode by rememberSaveable { mutableStateOf("CASH") }
  var selectedCustomerId by rememberSaveable { mutableStateOf<String?>(null) }
  var cashTenderedText by rememberSaveable { mutableStateOf("") }
  var khataPortionText by rememberSaveable { mutableStateOf("") }
  var splitCashText by rememberSaveable { mutableStateOf("") }
  var splitUpiText by rememberSaveable { mutableStateOf("") }
  var splitCardText by rememberSaveable { mutableStateOf("") }
  var ageVerified by rememberSaveable { mutableStateOf(false) }
  var billNotes by rememberSaveable { mutableStateOf("") }

  val upiOptions = remember(workspaceData.activeShop) {
    UpiQrGenerator.getMerchantUpiOptions(workspaceData.activeShop)
  }
  var selectedUpiVpa by rememberSaveable(workspaceData.activeShop?.id) {
    mutableStateOf(upiOptions.firstOrNull()?.vpa.orEmpty())
  }
  var activeUpiTrRef by remember { mutableStateOf(UpiQrGenerator.newUniqueTransactionRef("POS")) }

  var editingCartIndex by remember { mutableStateOf<Int?>(null) }
  var viewingBill by remember { mutableStateOf<SaleBillEntity?>(null) }
  var returningBillPair by remember { mutableStateOf<Pair<SaleBillEntity, List<SaleBillItemEntity>>?>(null) }

  LaunchedEffect(upiOptions) {
    if (selectedUpiVpa.isBlank() && upiOptions.isNotEmpty()) {
      selectedUpiVpa = upiOptions.first().vpa
    }
  }

  LaunchedEffect(latestCompletedBill?.bill?.id) {
    if (latestCompletedBill != null) {
      viewingBill = latestCompletedBill.bill
      onClearLatestCompletedBill()
    }
  }

  fun addProductOrVariant(
    product: ProductEntity,
    variant: ProductVariantEntity? = null,
    conversion: UnitConversionEntity? = null,
  ) {
    val basePrice = variant?.sellingPricePaise ?: product.sellingPricePaise
    val baseCost = variant?.purchaseCostPaise ?: product.purchaseCostPaise
    val factorMilli = conversion?.baseUnitsPerPackMilli ?: KiranaMoney.MILLI_SCALE
    val unitPrice = conversion?.packSellingPricePaise
      ?: if (conversion != null) UnitConversionEngine.computePackPriceFromBasePaise(basePrice, factorMilli) else basePrice
    val cost = conversion?.packPurchaseCostPaise
      ?: if (conversion != null) UnitConversionEngine.computePackPriceFromBasePaise(baseCost, factorMilli) else baseCost
    val unitLabel = conversion?.fromUnit ?: product.unit
    val idx = cartLines.indexOfFirst {
      it.productId == product.id && it.variantId == variant?.id && it.conversionId == conversion?.id
    }
    if (idx >= 0) {
      val existing = cartLines[idx]
      cartLines[idx] = existing.copy(qtyMilli = existing.qtyMilli + KiranaMoney.MILLI_SCALE)
    } else {
      val regType = PricingComplianceEngine.parseRegulationType(product.legalRegulationType)
      val allowLoose = product.allowLooseSale && !product.packSealedNoRepack && !regType.blocksLooseRepackaging
      cartLines += PosCartLineInput(
        productId = product.id,
        variantId = variant?.id,
        productName = product.name,
        variantLabel = variant?.variantName.orEmpty(),
        unit = unitLabel,
        qtyMilli = KiranaMoney.MILLI_SCALE,
        unitPricePaise = unitPrice,
        purchaseCostPaise = cost,
        gstBps = product.gstBps,
        isLooseWeight = allowLoose && product.unit.lowercase() in setOf("kg", "l", "ltr"),
        baseUnitsPerSaleUnitMilli = factorMilli,
        conversionId = conversion?.id,
      )
    }
    activeIdempotencyKey = IdGenerator.newUuid()
  }

  fun handleBarcodeCode(code: String) {
    val clean = code.trim()
    if (clean.isEmpty()) return
    val matchedConversion = workspaceData.unitConversions.firstOrNull {
      it.isActive && it.barcode.equals(clean, ignoreCase = true)
    }
    if (matchedConversion != null) {
      val prod = workspaceData.products.firstOrNull { it.id == matchedConversion.productId }
      if (prod != null) {
        addProductOrVariant(prod, null, matchedConversion)
        scanInput = ""
        onShowNotice("Scanned ${prod.name} (${matchedConversion.fromUnit}).", NoticeTone.SUCCESS)
        return
      }
    }
    val matchedVariant = workspaceData.variants.firstOrNull {
      it.barcode.equals(clean, ignoreCase = true)
    }
    if (matchedVariant != null) {
      val prod = workspaceData.products.firstOrNull { it.id == matchedVariant.productId }
      if (prod != null) {
        addProductOrVariant(prod, matchedVariant, null)
        scanInput = ""
        onShowNotice("Scanned ${prod.name} (${matchedVariant.variantName}).", NoticeTone.SUCCESS)
        return
      }
    }
    val matchedProd = workspaceData.products.firstOrNull {
      it.barcode.equals(clean, ignoreCase = true) || it.sku.equals(clean, ignoreCase = true)
    }
    if (matchedProd != null) {
      addProductOrVariant(matchedProd, null, null)
      scanInput = ""
      onShowNotice("Added ${matchedProd.name} to cart.", NoticeTone.SUCCESS)
    } else {
      productQuery = clean
      onShowNotice("Barcode $clean not matched directly; filtered catalog search.", NoticeTone.WARNING)
    }
  }

  val billDiscountValue = when (discountType) {
    DiscountType.FLAT_PAISE -> KiranaMoney.parseRupeesToPaise(discountText) ?: 0L
    DiscountType.PERCENT_BPS -> KiranaMoney.parsePercentToBps(discountText).toLong()
  }
  val lineCalcs = cartLines.map {
    KiranaMoney.calculateLine(it.unitPricePaise, it.qtyMilli, it.gstBps, it.discountPaise, taxMode)
  }
  val totals = KiranaMoney.calculateBillTotals(lineCalcs, discountType, billDiscountValue)

  val requiredMinAge = remember(cartLines.toList(), workspaceData.products) {
    cartLines.maxOfOrNull { line ->
      val prod = workspaceData.products.firstOrNull { it.id == line.productId }
      if (prod == null) 0
      else maxOf(prod.minAgeYears, PricingComplianceEngine.parseRegulationType(prod.legalRegulationType).minAgeYears)
        .let { age -> if (prod.isAgeRestricted && age == 0) 18 else age }
    } ?: 0
  }

  val khataPortionPaise = when (paymentMode) {
    "KHATA" -> totals.grandTotalPaise
    "SPLIT" -> (KiranaMoney.parseRupeesToPaise(khataPortionText) ?: 0L).coerceIn(0L, totals.grandTotalPaise)
    else -> 0L
  }
  val splitCashPaise = if (paymentMode == "SPLIT") (KiranaMoney.parseRupeesToPaise(splitCashText) ?: 0L) else 0L
  val splitUpiPaise = if (paymentMode == "SPLIT") (KiranaMoney.parseRupeesToPaise(splitUpiText) ?: 0L) else 0L
  val splitCardPaise = if (paymentMode == "SPLIT") (KiranaMoney.parseRupeesToPaise(splitCardText) ?: 0L) else 0L
  val splitPaidTotalPaise = splitCashPaise + splitUpiPaise + splitCardPaise
  val splitOutstandingPaise = (totals.grandTotalPaise - khataPortionPaise - splitPaidTotalPaise).coerceAtLeast(0L)

  val payableNowPaise = when (paymentMode) {
    "CASH" -> totals.grandTotalPaise
    "SPLIT" -> splitCashPaise.coerceAtLeast(0L)
    "UPI", "CARD" -> totals.grandTotalPaise
    else -> 0L
  }
  val cashTenderedPaise = KiranaMoney.parseRupeesToPaise(cashTenderedText) ?: 0L
  val changePaise = KiranaMoney.calculateCashChangePaise(payableNowPaise, cashTenderedPaise)

  val upiQrAmountPaise = when (paymentMode) {
    "UPI" -> totals.grandTotalPaise
    "SPLIT" -> if (splitUpiPaise > 0L) splitUpiPaise else (totals.grandTotalPaise - khataPortionPaise - splitCashPaise - splitCardPaise).coerceAtLeast(0L)
    else -> 0L
  }

  val quickShortcuts = remember(workspaceData.products) {
    val flagged = workspaceData.products.filter { it.isQuickShortcut }
    if (flagged.isNotEmpty()) flagged else workspaceData.products.take(8)
  }
  val filteredProducts = remember(workspaceData.products, productQuery) {
    workspaceData.products.filter { p ->
      KiranaTransliterator.matchesRegionalQuery(productQuery, p.name, p.sku, p.barcode, p.category, p.brand)
    }.take(16)
  }

  Column(
    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    // Top mode switcher + Held Bills pill
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
          selected = selectedTab == "POS",
          onClick = { selectedTab = "POS" },
          label = { Text("POS Counter (${cartLines.size})") },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = OskhetriColors.EmeraldSubtle,
            selectedLabelColor = OskhetriColors.Emerald,
          ),
        )
        FilterChip(
          selected = selectedTab == "BILLS",
          onClick = { selectedTab = "BILLS" },
          label = { Text("Invoices (${workspaceData.saleBills.size})") },
          colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = OskhetriColors.EmeraldSubtle,
            selectedLabelColor = OskhetriColors.Emerald,
          ),
        )
      }
      OskhetriButton(
        text = "Held (${workspaceData.heldBills.size})",
        onClick = { showHeldBillsDialog = true },
        variant = OskhetriButtonVariant.OUTLINE,
        leadingIcon = Icons.Outlined.PlayCircleOutline,
        testTag = "pos_held_bills_button",
      )
    }

    if (selectedTab == "POS") {
      // 1. HID / USB + Camera Barcode Scanner Bar
      OskhetriCard {
        Text("Counter POS & Smart Billing", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(Modifier.weight(1f)) {
            OskhetriTextField(
              value = scanInput,
              onValueChange = { next ->
                if (next.endsWith("\n")) {
                  handleBarcodeCode(next.trim())
                } else {
                  scanInput = next
                }
              },
              label = "Scan / Enter Barcode or SKU (HID Ready)",
              placeholder = "8901058852417",
              leadingIcon = Icons.Outlined.QrCodeScanner,
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
              testTag = "pos_barcode_input",
            )
          }
          OskhetriButton(
            text = "Scan",
            onClick = {
              if (scanInput.isNotBlank()) handleBarcodeCode(scanInput)
              else showCameraScanner = true
            },
            leadingIcon = Icons.Outlined.QrCodeScanner,
            testTag = "pos_camera_scan_button",
          )
        }

        if (quickShortcuts.isNotEmpty()) {
          Spacer(Modifier.height(10.dp))
          Text("Quick Product Shortcuts", style = MaterialTheme.typography.labelMedium, color = OskhetriColors.NeutralGrey)
          Spacer(Modifier.height(6.dp))
          LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(quickShortcuts, key = { it.id }) { prod ->
              Surface(
                onClick = { addProductOrVariant(prod) },
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
              ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                  Text(prod.name, style = MaterialTheme.typography.labelLarge)
                  Text(
                    "${formatInr(prod.sellingPricePaise)} / ${prod.unit}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OskhetriColors.Emerald,
                  )
                }
              }
            }
          }
        }
      }

      // 2. Catalog Search, Conversions & Add
      OskhetriCard {
        OskhetriSearchBar(
          query = productQuery,
          onQueryChange = { productQuery = it },
          placeholder = "Search catalog by product, brand, category, SKU...",
          testTag = "pos_product_search",
        )
        Spacer(Modifier.height(8.dp))
        if (filteredProducts.isEmpty()) {
          Text(
            "No catalog items match search. Add items in Products first.",
            style = MaterialTheme.typography.bodySmall,
            color = OskhetriColors.NeutralGrey,
          )
        } else {
          filteredProducts.take(6).forEachIndexed { idx, prod ->
            val vars = workspaceData.variants.filter { it.productId == prod.id }
            val convs = workspaceData.unitConversions.filter { it.productId == prod.id && it.isActive }
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(prod.name, style = MaterialTheme.typography.titleSmall)
                  Text(
                    "${prod.sku} • Stock: ${prod.stockQty} ${prod.unit} • GST ${prod.gstBps / 100}%" +
                      (if (prod.allowLooseSale && !prod.packSealedNoRepack) " • Loose OK" else "") +
                      (if (vars.isNotEmpty()) " • ${vars.size} var" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = OskhetriColors.NeutralGrey,
                  )
                }
                OskhetriButton(
                  text = "+ ${formatInr(prod.sellingPricePaise)}",
                  onClick = { addProductOrVariant(prod) },
                  variant = OskhetriButtonVariant.OUTLINE,
                )
              }
              if (convs.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  items(convs, key = { it.id }) { conv ->
                    val packRate = conv.packSellingPricePaise
                      ?: UnitConversionEngine.computePackPriceFromBasePaise(prod.sellingPricePaise, conv.baseUnitsPerPackMilli)
                    FilterChip(
                      selected = false,
                      onClick = { addProductOrVariant(prod, null, conv) },
                      label = { Text("+1 ${conv.fromUnit} (${formatInr(packRate)})") },
                    )
                  }
                }
              }
            }
            if (idx < minOf(5, filteredProducts.lastIndex)) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
          }
        }
      }

      // 3. Active Cart & Loose-Weight / ₹-Worth / Variant Controls
      OskhetriCard {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text("Active Cart (${cartLines.size} line${if (cartLines.size == 1) "" else "s"})", style = MaterialTheme.typography.titleMedium)
          if (cartLines.isNotEmpty()) {
            OskhetriButton(
              text = "Hold Bill",
              onClick = {
                val cust = workspaceData.customers.firstOrNull { it.id == selectedCustomerId }
                onHoldBill(
                  cust?.name ?: "Counter Hold",
                  cust?.id,
                  cust?.name ?: "Walk-in Customer",
                  taxMode,
                  discountType,
                  billDiscountValue,
                  cartLines.toList(),
                ) {
                  cartLines.clear()
                  resumedHeldBillId = null
                  activeIdempotencyKey = IdGenerator.newUuid()
                }
              },
              variant = OskhetriButtonVariant.OUTLINE,
              leadingIcon = Icons.Outlined.PauseCircleOutline,
              testTag = "pos_hold_bill_button",
            )
          }
        }
        Spacer(Modifier.height(8.dp))

        if (cartLines.isEmpty()) {
          OskhetriEmptyState(
            title = "Cart is empty",
            subtitle = "Scan a barcode or tap any product above to start billing.",
            icon = Icons.Outlined.ReceiptLong,
          )
        } else {
          cartLines.forEachIndexed { index, line ->
            val calc = lineCalcs[index]
            Row(
              modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = line.productName + if (line.variantLabel.isNotBlank()) " • ${line.variantLabel}" else "",
                  style = MaterialTheme.typography.titleSmall,
                )
                Text(
                  text = "${KiranaMoney.formatMilli(line.qtyMilli, line.unit)} x ${formatInr(line.unitPricePaise)} • GST ${line.gstBps / 100}%",
                  style = MaterialTheme.typography.bodySmall,
                  color = OskhetriColors.NeutralGrey,
                )
                if (line.discountPaise > 0L) {
                  Text(
                    text = "Line disc: -${formatInr(line.discountPaise)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = OskhetriColors.Emerald,
                  )
                }
              }
              Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                  val next = line.qtyMilli - KiranaMoney.MILLI_SCALE
                  if (next <= 0L) cartLines.removeAt(index) else cartLines[index] = line.copy(qtyMilli = next)
                  activeIdempotencyKey = IdGenerator.newUuid()
                }) {
                  Icon(Icons.Outlined.Remove, contentDescription = "Decrease quantity")
                }
                Text(formatInr(calc.totalPaise), style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = {
                  cartLines[index] = line.copy(qtyMilli = line.qtyMilli + KiranaMoney.MILLI_SCALE)
                  activeIdempotencyKey = IdGenerator.newUuid()
                }) {
                  Icon(Icons.Outlined.Add, contentDescription = "Increase quantity")
                }
                IconButton(onClick = { editingCartIndex = index }) {
                  Icon(Icons.Outlined.Edit, contentDescription = "Edit loose weight, conversion, or variant")
                }
                IconButton(onClick = {
                  cartLines.removeAt(index)
                  activeIdempotencyKey = IdGenerator.newUuid()
                }) {
                  Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove line")
                }
              }
            }
            if (index < cartLines.lastIndex) {
              HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            }
          }
        }
      }

      // 4. Tax, Discounts, Customer, Split Payment, Age Compliance & UPI QR
      if (cartLines.isNotEmpty()) {
        OskhetriCard {
          Text("Tax, Discounts & Settlement", style = MaterialTheme.typography.titleMedium)
          Spacer(Modifier.height(8.dp))

          // Tax mode
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TaxMode.entries.forEach { mode ->
              FilterChip(
                selected = taxMode == mode,
                onClick = { taxMode = mode },
                label = { Text(if (mode == TaxMode.INCLUSIVE) "GST Inclusive (MRP)" else "GST Exclusive") },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = OskhetriColors.EmeraldSubtle,
                  selectedLabelColor = OskhetriColors.Emerald,
                ),
              )
            }
          }

          // Bill discount
          Spacer(Modifier.height(8.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
              selected = discountType == DiscountType.FLAT_PAISE,
              onClick = { discountType = DiscountType.FLAT_PAISE },
              label = { Text("Flat ₹") },
            )
            FilterChip(
              selected = discountType == DiscountType.PERCENT_BPS,
              onClick = { discountType = DiscountType.PERCENT_BPS },
              label = { Text("% Off") },
            )
            Box(Modifier.weight(1f)) {
              OskhetriTextField(
                value = discountText,
                onValueChange = { discountText = it },
                label = if (discountType == DiscountType.FLAT_PAISE) "Bill Discount (₹)" else "Bill Discount (%)",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              )
            }
          }

          // Customer link (for Khata, Split & Digital Invoice)
          if (workspaceData.customers.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Customer Account (Required for Khata / Credit Split)", style = MaterialTheme.typography.labelMedium, color = OskhetriColors.NeutralGrey)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              item {
                FilterChip(
                  selected = selectedCustomerId == null,
                  onClick = { selectedCustomerId = null },
                  label = { Text("Walk-in") },
                )
              }
              items(workspaceData.customers, key = { it.id }) { cust ->
                FilterChip(
                  selected = selectedCustomerId == cust.id,
                  onClick = { selectedCustomerId = cust.id },
                  label = { Text("${cust.name} (${formatInr(cust.khataBalancePaise)})") },
                )
              }
            }
          }

          // Statutory Age Verification Gate (Indian 18+/21+ regulated products)
          if (requiredMinAge > 0) {
            Spacer(Modifier.height(8.dp))
            OskhetriNotificationBanner(
              message = "Cart includes age-restricted item(s) requiring customer ID check (${requiredMinAge}+ years).",
              tone = NoticeTone.WARNING,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(checked = ageVerified, onCheckedChange = { ageVerified = it })
              Text("Customer verified ${requiredMinAge}+ years with valid ID", style = MaterialTheme.typography.bodySmall)
            }
          }

          // Payment mode
          Spacer(Modifier.height(8.dp))
          Text("Payment Mode", style = MaterialTheme.typography.labelMedium, color = OskhetriColors.NeutralGrey)
          LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf("CASH", "UPI", "CARD", "KHATA", "SPLIT")) { mode ->
              FilterChip(
                selected = paymentMode == mode,
                onClick = {
                  paymentMode = mode
                  activeUpiTrRef = UpiQrGenerator.newUniqueTransactionRef("POS")
                },
                label = { Text(mode) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = OskhetriColors.EmeraldSubtle,
                  selectedLabelColor = OskhetriColors.Emerald,
                ),
              )
            }
          }

          if (paymentMode == "SPLIT") {
            Spacer(Modifier.height(8.dp))
            OskhetriNotificationBanner(
              message = "Split Tenders (e.g. ₹50 bill = ₹30 UPI + ₹20 Cash). Leaving an unpaid remainder keeps it as Outstanding Balance.",
              tone = NoticeTone.INFO,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Box(Modifier.weight(1f)) {
                OskhetriTextField(
                  value = splitCashText,
                  onValueChange = { splitCashText = it },
                  label = "Cash (₹)",
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                  testTag = "pos_split_cash_input",
                )
              }
              Box(Modifier.weight(1f)) {
                OskhetriTextField(
                  value = splitUpiText,
                  onValueChange = { splitUpiText = it },
                  label = "UPI (₹)",
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                  testTag = "pos_split_upi_input",
                )
              }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Box(Modifier.weight(1f)) {
                OskhetriTextField(
                  value = splitCardText,
                  onValueChange = { splitCardText = it },
                  label = "Card / Bank (₹)",
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
              }
              Box(Modifier.weight(1f)) {
                OskhetriTextField(
                  value = khataPortionText,
                  onValueChange = { khataPortionText = it },
                  label = "Khata Credit (₹)",
                  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
              }
            }
            Spacer(Modifier.height(4.dp))
            Text(
              "Allocated Now: ${formatInr(splitPaidTotalPaise)} • Khata: ${formatInr(khataPortionPaise)} • Unpaid Balance: ${formatInr(splitOutstandingPaise)}",
              style = MaterialTheme.typography.labelMedium,
              color = if (splitOutstandingPaise > 0L) MaterialTheme.colorScheme.error else OskhetriColors.Emerald,
            )
          }

          if (paymentMode == "UPI" || (paymentMode == "SPLIT" && splitUpiPaise > 0L)) {
            Spacer(Modifier.height(8.dp))
            if (upiOptions.isNotEmpty()) {
              Text("Merchant VPA for QR Collect", style = MaterialTheme.typography.labelMedium, color = OskhetriColors.NeutralGrey)
              LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(upiOptions, key = { it.vpa }) { opt ->
                  FilterChip(
                    selected = selectedUpiVpa.equals(opt.vpa, ignoreCase = true),
                    onClick = { selectedUpiVpa = opt.vpa },
                    label = { Text("${opt.label}: ${opt.vpa}") },
                  )
                }
              }
            }
            OskhetriNotificationBanner(
              message = "UPI payments are recorded as Unverified QR/UPI until reconciled in Invoices or bank webhook. Only physical Cash enters the Cash Drawer.",
              tone = NoticeTone.WARNING,
            )
          }

          if (paymentMode == "CASH" || (paymentMode == "SPLIT" && splitCashPaise > 0L)) {
            Spacer(Modifier.height(8.dp))
            OskhetriTextField(
              value = cashTenderedText,
              onValueChange = { cashTenderedText = it },
              label = "Cash Tendered (₹) — Cash Portion ${formatInr(payableNowPaise)}",
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              testTag = "pos_cash_tendered_input",
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              listOf(
                "Exact" to (payableNowPaise / 100.0).toString(),
                "₹100" to "100",
                "₹500" to "500",
                "₹2000" to "2000",
              ).forEach { (label, valStr) ->
                FilterChip(
                  selected = cashTenderedText == valStr,
                  onClick = { cashTenderedText = valStr },
                  label = { Text(label) },
                )
              }
            }
            if (cashTenderedPaise > 0L) {
              Text(
                text = "Change to Return: ${formatInr(changePaise)}",
                style = MaterialTheme.typography.titleSmall,
                color = OskhetriColors.Emerald,
              )
            }
          }

          Spacer(Modifier.height(8.dp))
          OskhetriTextField(
            value = billNotes,
            onValueChange = { billNotes = it },
            label = "Bill Notes (optional)",
          )

          Spacer(Modifier.height(10.dp))
          HorizontalDivider(color = MaterialTheme.colorScheme.outline)
          Spacer(Modifier.height(8.dp))
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Subtotal • CGST ${formatInr(totals.totalCgstPaise)} • SGST ${formatInr(totals.totalSgstPaise)}", style = MaterialTheme.typography.bodySmall, color = OskhetriColors.NeutralGrey)
            Text(formatInr(totals.subtotalBeforeDiscountPaise), style = MaterialTheme.typography.bodySmall)
          }
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("GRAND TOTAL", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(formatInr(totals.grandTotalPaise), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = OskhetriColors.Emerald)
          }

          Spacer(Modifier.height(12.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if ((paymentMode == "UPI" || paymentMode == "SPLIT") && upiQrAmountPaise > 0L) {
              OskhetriButton(
                text = "UPI QR (${formatInr(upiQrAmountPaise)})",
                onClick = { showUpiPreview = true },
                variant = OskhetriButtonVariant.OUTLINE,
                leadingIcon = Icons.Outlined.QrCode2,
                testTag = "pos_show_upi_qr_btn",
              )
            }
            OskhetriButton(
              text = "Complete Bill (${formatInr(totals.grandTotalPaise)})",
              enabled = requiredMinAge == 0 || ageVerified,
              onClick = {
                val splitList = if (paymentMode == "SPLIT") {
                  buildList {
                    if (splitCashPaise > 0L) add(SplitTenderInput("CASH", splitCashPaise))
                    if (splitUpiPaise > 0L) add(SplitTenderInput("UPI", splitUpiPaise, upiVpaUsed = selectedUpiVpa, upiTrRef = activeUpiTrRef))
                    if (splitCardPaise > 0L) add(SplitTenderInput("CARD", splitCardPaise))
                  }
                } else emptyList()
                val key = activeIdempotencyKey
                onCompleteBill(
                  key,
                  cartLines.toList(),
                  paymentMode,
                  taxMode,
                  discountType,
                  billDiscountValue,
                  selectedCustomerId,
                  cashTenderedPaise,
                  khataPortionPaise,
                  billNotes,
                  resumedHeldBillId,
                  splitList,
                  ageVerified,
                  if (paymentMode == "UPI" || splitUpiPaise > 0L) selectedUpiVpa else "",
                  if (paymentMode == "UPI" || splitUpiPaise > 0L) activeUpiTrRef else "",
                ) {
                  cartLines.clear()
                  discountText = ""
                  cashTenderedText = ""
                  khataPortionText = ""
                  splitCashText = ""
                  splitUpiText = ""
                  splitCardText = ""
                  ageVerified = false
                  billNotes = ""
                  resumedHeldBillId = null
                  activeIdempotencyKey = IdGenerator.newUuid()
                  activeUpiTrRef = UpiQrGenerator.newUniqueTransactionRef("POS")
                }
              },
              leadingIcon = Icons.Outlined.ReceiptLong,
              modifier = Modifier.weight(1f),
              testTag = "billing_submit_button",
            )
          }
        }
      }
    } else {
      // Invoices, Payment Verification & Returns History
      if (workspaceData.saleBills.isEmpty()) {
        OskhetriEmptyState(
          title = "No POS invoices yet",
          subtitle = "Completed counter bills appear here with thermal tickets, PDF invoices, payment verification, and returns.",
          icon = Icons.Outlined.ReceiptLong,
        )
      } else {
        OskhetriDataTable(
          columns = listOf(
            TableColumn("Bill #", 1.15f),
            TableColumn("Customer / Mode", 1.35f),
            TableColumn("Total / Due", 1.0f),
            TableColumn("Pay Status", 1.0f),
          ),
          rows = workspaceData.saleBills,
          rowCells = { b ->
            val hasUnverified = workspaceData.salePaymentRecords.any {
              it.billId == b.id && it.status == PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name
            }
            val payTag = when {
              b.outstandingPaise > 0L -> "DUE ${formatInr(b.outstandingPaise)}"
              hasUnverified -> "UPI UNVERIFIED"
              else -> b.status
            }
            listOf(
              b.billNumber,
              "${b.customerName} (${b.paymentMode})",
              formatInr(b.grandTotalPaise),
              payTag,
            )
          },
          onRowClick = { bill -> viewingBill = bill },
        )
      }
    }
  }

  if (showCameraScanner) {
    CameraBarcodeScannerDialog(
      title = "Scan Product Barcode for POS",
      onBarcodeDetected = { handleBarcodeCode(it) },
      onDismiss = { showCameraScanner = false },
    )
  }

  editingCartIndex?.let { idx ->
    val line = cartLines.getOrNull(idx)
    if (line != null) {
      val prod = workspaceData.products.firstOrNull { it.id == line.productId }
      val vars = workspaceData.variants.filter { it.productId == line.productId }
      val convs = workspaceData.unitConversions.filter { it.productId == line.productId && it.isActive }
      CartLineCustomizeDialog(
        line = line,
        product = prod,
        variants = vars,
        conversions = convs,
        onDismiss = { editingCartIndex = null },
        onSave = { updated ->
          cartLines[idx] = updated
          activeIdempotencyKey = IdGenerator.newUuid()
          editingCartIndex = null
        },
      )
    }
  }

  if (showHeldBillsDialog) {
    HeldBillsDialog(
      heldBills = workspaceData.heldBills,
      onDismiss = { showHeldBillsDialog = false },
      onResume = { held ->
        val restored = parseHeldLines(held)
        cartLines.clear()
        cartLines.addAll(restored)
        selectedCustomerId = held.customerId
        taxMode = runCatching { TaxMode.valueOf(held.taxMode) }.getOrDefault(TaxMode.INCLUSIVE)
        discountType = runCatching { DiscountType.valueOf(held.discountType) }.getOrDefault(DiscountType.FLAT_PAISE)
        discountText = if (held.discountValue > 0L) (held.discountValue / 100.0).toString() else ""
        resumedHeldBillId = held.id
        activeIdempotencyKey = IdGenerator.newUuid()
        selectedTab = "POS"
        showHeldBillsDialog = false
        onShowNotice("Resumed held bill '${held.label}'.", NoticeTone.INFO)
      },
      onDiscard = { id -> onDiscardHeldBill(id) },
    )
  }

  if (showUpiPreview) {
    UpiQrPaymentDialog(
      shop = workspaceData.activeShop,
      amountPaise = upiQrAmountPaise,
      referenceNumber = activeUpiTrRef,
      initialVpa = selectedUpiVpa,
      onVpaSelected = { selectedUpiVpa = it },
      onDismiss = { showUpiPreview = false },
    )
  }

  viewingBill?.let { bill ->
    val liveBill = workspaceData.saleBills.firstOrNull { it.id == bill.id } ?: bill
    val custLangCode = workspaceData.customers.firstOrNull { it.id == liveBill.customerId }?.preferredReceiptLanguage
    val billPayments = workspaceData.salePaymentRecords.filter { it.billId == liveBill.id }
    DigitalInvoiceDialog(
      shop = workspaceData.activeShop,
      bill = liveBill,
      salePayments = billPayments,
      initialReceiptLanguage = AppLanguage.fromCode(custLangCode),
      loadItems = loadBillItems,
      onShowNotice = onShowNotice,
      onOpenReturnDialog = { items ->
        viewingBill = null
        returningBillPair = liveBill to items
      },
      onReconcileSalePayment = onReconcileSalePayment,
      onRecordAdditionalPayment = onRecordAdditionalSalePayment,
      onRefundSalePayment = onRefundSalePaymentTender,
      onDismiss = { viewingBill = null },
    )
  }

  returningBillPair?.let { (bill, items) ->
    ReturnBillDialog(
      bill = bill,
      items = items,
      onDismiss = { returningBillPair = null },
      onConfirmReturn = { returnMap, refundMode, reason ->
        onReturnBillItems(bill.id, returnMap, refundMode, reason)
        returningBillPair = null
      },
    )
  }
}
