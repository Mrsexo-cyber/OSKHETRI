package com.example.core.compliance

import com.example.core.money.KiranaMoney
import com.example.core.money.TaxMode
import com.example.data.local.LegalRegulationType
import com.example.data.local.ProductEntity
import com.example.data.local.ProductVariantEntity
import java.math.BigDecimal
import java.math.RoundingMode

data class SmartPriceBreakdown(
  val purchaseCostPaise: Long,
  val mrpPaise: Long,
  val sellingPricePaise: Long,
  val gstBps: Int,
  val profitPerUnitPaise: Long,
  val marginBps: Int,
  val markupBps: Int,
  val netExTaxPaise: Long,
  val gstComponentPaise: Long,
)

object PricingComplianceEngine {
  private val TEN_THOUSAND = BigDecimal(10_000)

  fun parseRegulationType(raw: String): LegalRegulationType {
    return LegalRegulationType.entries.firstOrNull { it.name == raw } ?: LegalRegulationType.NONE
  }

  fun analyzeMarginAndTax(
    purchaseCostPaise: Long,
    mrpPaise: Long,
    sellingPricePaise: Long,
    gstBps: Int,
    isTaxInclusive: Boolean,
  ): SmartPriceBreakdown {
    val line = KiranaMoney.calculateLine(
      unitPricePaise = sellingPricePaise,
      qtyMilli = KiranaMoney.MILLI_SCALE,
      gstBps = gstBps,
      discountPaise = 0L,
      taxMode = if (isTaxInclusive) TaxMode.INCLUSIVE else TaxMode.EXCLUSIVE,
    )
    val profit = sellingPricePaise - purchaseCostPaise
    val marginBps = if (sellingPricePaise > 0L) {
      BigDecimal(profit)
        .multiply(TEN_THOUSAND)
        .divide(BigDecimal(sellingPricePaise), 0, RoundingMode.HALF_UP)
        .toInt()
    } else 0
    val markupBps = if (purchaseCostPaise > 0L) {
      BigDecimal(profit)
        .multiply(TEN_THOUSAND)
        .divide(BigDecimal(purchaseCostPaise), 0, RoundingMode.HALF_UP)
        .toInt()
    } else 0

    return SmartPriceBreakdown(
      purchaseCostPaise = purchaseCostPaise,
      mrpPaise = mrpPaise,
      sellingPricePaise = sellingPricePaise,
      gstBps = gstBps,
      profitPerUnitPaise = profit,
      marginBps = marginBps,
      markupBps = markupBps,
      netExTaxPaise = line.taxablePaise,
      gstComponentPaise = line.gstPaise,
    )
  }

  /**
   * Enforces Indian Legal Metrology Act (Packaged Commodities Rules):
   * - Pre-packaged goods cannot be sold above declared MRP.
   * - Regulated / sealed products cannot be broken open for loose repackaging.
   */
  fun validateProductPricingAndPackaging(
    productName: String,
    isPackagedGood: Boolean,
    allowLooseSale: Boolean,
    legalRegulationType: LegalRegulationType,
    isAgeRestricted: Boolean,
    minAgeYears: Int,
    packSealedNoRepack: Boolean,
    purchaseCostPaise: Long,
    mrpPaise: Long,
    sellingPricePaise: Long,
    gstBps: Int,
  ) {
    require(purchaseCostPaise >= 0L && mrpPaise >= 0L && sellingPricePaise >= 0L) {
      "Prices and purchase cost cannot be negative."
    }
    require(gstBps in 0..2_800) {
      "Indian GST slab must be between 0% and 28% (2800 bps)."
    }

    if ((isPackagedGood || legalRegulationType == LegalRegulationType.PACKAGED_MRP_LOCKED) && mrpPaise > 0L) {
      require(sellingPricePaise <= mrpPaise) {
        "Indian Legal Metrology Rule: '$productName' selling price (${KiranaMoney.lineGrossPaise(sellingPricePaise, 1000) / 100.0}) cannot exceed MRP (₹${mrpPaise / 100.0})."
      }
    }

    if (allowLooseSale && (packSealedNoRepack || legalRegulationType.blocksLooseRepackaging)) {
      throw IllegalArgumentException(
        "Compliance block: '$productName' (${legalRegulationType.label}) requires sealed original packaging and cannot be broken into loose sales or repackaged.",
      )
    }

    if (isAgeRestricted || legalRegulationType.minAgeYears > 0) {
      val effectiveMinAge = maxOf(minAgeYears, legalRegulationType.minAgeYears)
      require(effectiveMinAge in 18..25) {
        "Set statutory minimum age (18 to 25 years) for age-restricted product '$productName'."
      }
    }
  }

  fun validateVariantPricing(
    product: ProductEntity,
    variant: ProductVariantEntity,
  ) {
    if (product.isPackagedGood && variant.mrpPaise > 0L) {
      require(variant.sellingPricePaise <= variant.mrpPaise) {
        "Indian Legal Metrology Rule: Variant '${variant.variantName}' selling price cannot exceed MRP."
      }
    }
    val regType = parseRegulationType(product.legalRegulationType)
    if (variant.allowLooseSale && (variant.packSealedNoRepack || product.packSealedNoRepack || regType.blocksLooseRepackaging)) {
      throw IllegalArgumentException(
        "Compliance block: Variant '${variant.variantName}' cannot enable loose repackaging on a sealed/regulated item.",
      )
    }
  }

  /**
   * Validates POS sale compliance for each line before bill commitment.
   */
  fun validatePosLineSale(
    product: ProductEntity,
    billedUnitPricePaise: Long,
    baseUnitsPerSaleUnitMilli: Long,
    isLooseSaleAttempt: Boolean,
    ageVerifiedAttested: Boolean,
    variant: ProductVariantEntity? = null,
  ) {
    val regType = parseRegulationType(product.legalRegulationType)
    val effectiveMrpPaise = variant?.mrpPaise?.takeIf { it > 0L } ?: product.mrpPaise
    val effectivePackSealed = (variant?.packSealedNoRepack == true) || product.packSealedNoRepack
    val effectiveAllowLoose = (variant?.allowLooseSale == true) || product.allowLooseSale

    // 1. MRP Cap Enforcement for packaged goods
    if ((product.isPackagedGood || regType == LegalRegulationType.PACKAGED_MRP_LOCKED) && effectiveMrpPaise > 0L) {
      val maxAllowedPricePaise = if (baseUnitsPerSaleUnitMilli == KiranaMoney.MILLI_SCALE) {
        effectiveMrpPaise
      } else {
        KiranaMoney.lineGrossPaise(effectiveMrpPaise, baseUnitsPerSaleUnitMilli)
      }
      require(billedUnitPricePaise <= maxAllowedPricePaise) {
        "MRP Lock: Cannot sell '${product.name}' above MRP (max ₹${maxAllowedPricePaise / 100.0} for selected unit)."
      }
    }

    // 2. Sealed / Regulated Goods No-Loose-Repackaging Check
    if (isLooseSaleAttempt) {
      if (!effectiveAllowLoose || effectivePackSealed || regType.blocksLooseRepackaging) {
        throw IllegalArgumentException(
          "Packaging Restriction: '${product.name}' must be sold in original sealed units (${regType.label}). Loose breaking/repackaging is blocked.",
        )
      }
    }

    // 3. Age-Restricted Sale Attestation Check
    val effectiveMinAge = maxOf(product.minAgeYears, regType.minAgeYears)
    if (product.isAgeRestricted || effectiveMinAge > 0) {
      val requiredAge = effectiveMinAge.coerceAtLeast(18)
      require(ageVerifiedAttested) {
        "Statutory Age Check ($requiredAge+): Verify customer government ID before billing '${product.name}'."
      }
    }
  }
}
