package com.example.core.inventory

import com.example.core.money.KiranaMoney
import java.math.BigDecimal
import java.math.RoundingMode

data class StandardUnitPreset(
  val fromUnit: String,
  val toBaseUnit: String,
  val baseUnitsPerPackMilli: Long,
  val label: String,
)

object UnitConversionEngine {
  private val MILLI_DEC = BigDecimal(KiranaMoney.MILLI_SCALE)

  val COMMON_PRESETS: List<StandardUnitPreset> = listOf(
    StandardUnitPreset("bundle", "pkt", 12_000L, "1 Bundle = 12 Packets"),
    StandardUnitPreset("carton", "pkt", 24_000L, "1 Carton = 24 Packets"),
    StandardUnitPreset("dozen", "pcs", 12_000L, "1 Dozen = 12 Pcs"),
    StandardUnitPreset("box", "pcs", 10_000L, "1 Box = 10 Pcs"),
    StandardUnitPreset("tray", "pcs", 30_000L, "1 Tray = 30 Pcs"),
    StandardUnitPreset("kg", "g", 1_000_000L, "1 Kg = 1000 g"),
    StandardUnitPreset("500g", "kg", 500L, "1 Pouch (500g) = 0.500 Kg"),
    StandardUnitPreset("250g", "kg", 250L, "1 Pouch (250g) = 0.250 Kg"),
    StandardUnitPreset("100g", "kg", 100L, "1 Pack (100g) = 0.100 Kg"),
    StandardUnitPreset("L", "ml", 1_000_000L, "1 Litre = 1000 ml"),
    StandardUnitPreset("500ml", "L", 500L, "1 Bottle (500ml) = 0.500 L"),
    StandardUnitPreset("250ml", "L", 250L, "1 Bottle (250ml) = 0.250 L"),
  )

  fun defaultLooseQuickSteps(baseUnit: String): List<Pair<String, Long>> {
    return when (baseUnit.trim().lowercase()) {
      "kg", "l", "ltr", "litre" -> listOf(
        "100${if (baseUnit.lowercase() == "kg") "g" else "ml"}" to 100L,
        "250${if (baseUnit.lowercase() == "kg") "g" else "ml"}" to 250L,
        "500${if (baseUnit.lowercase() == "kg") "g" else "ml"}" to 500L,
        "1 $baseUnit" to 1_000L,
      )
      "g", "gm" -> listOf(
        "50 g" to 50_000L,
        "100 g" to 100_000L,
        "250 g" to 250_000L,
        "500 g" to 500_000L,
      )
      "ml" -> listOf(
        "100 ml" to 100_000L,
        "250 ml" to 250_000L,
        "500 ml" to 500_000L,
      )
      else -> listOf(
        "1 $baseUnit" to 1_000L,
        "2 $baseUnit" to 2_000L,
        "5 $baseUnit" to 5_000L,
        "10 $baseUnit" to 10_000L,
      )
    }
  }

  /**
   * Converts a pack/bulk quantity (in milli-packs, e.g. 5 bundles = 5000) into base units (milli).
   * Example: 5 bundles (5000) * 12 pkts/bundle (12000) / 1000 = 60,000 milli = 60 packets.
   */
  fun convertPackQtyToBaseMilli(
    packQtyMilli: Long,
    baseUnitsPerPackMilli: Long,
  ): Long {
    require(packQtyMilli > 0L) { "Pack quantity must be greater than zero." }
    require(baseUnitsPerPackMilli > 0L) { "Conversion factor must be greater than zero." }
    return BigDecimal(packQtyMilli)
      .multiply(BigDecimal(baseUnitsPerPackMilli))
      .divide(MILLI_DEC, 0, RoundingMode.HALF_UP)
      .longValueExact()
      .coerceAtLeast(1L)
  }

  /**
   * Derives cost or price per 1 base unit from a pack/bundle rate.
   * Example: Bundle cost ₹180 (18000 paise) / 12 pkts (12000 milli) = ₹15.00/pkt (1500 paise).
   */
  fun computeBaseUnitPricePaise(
    packPricePaise: Long,
    baseUnitsPerPackMilli: Long,
  ): Long {
    if (packPricePaise <= 0L || baseUnitsPerPackMilli <= 0L) return 0L
    return BigDecimal(packPricePaise)
      .multiply(MILLI_DEC)
      .divide(BigDecimal(baseUnitsPerPackMilli), 0, RoundingMode.HALF_UP)
      .longValueExact()
  }

  /**
   * Derives suggested price/cost for a pack unit given base-unit rate.
   */
  fun computePackPriceFromBasePaise(
    baseUnitPricePaise: Long,
    baseUnitsPerPackMilli: Long,
  ): Long {
    if (baseUnitPricePaise <= 0L || baseUnitsPerPackMilli <= 0L) return 0L
    return BigDecimal(baseUnitPricePaise)
      .multiply(BigDecimal(baseUnitsPerPackMilli))
      .divide(MILLI_DEC, 0, RoundingMode.HALF_UP)
      .longValueExact()
  }
}
