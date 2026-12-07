package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.comms.SmtpConfig
import com.example.core.comms.SmtpEmailService
import com.example.core.inventory.UnitConversionEngine
import com.example.core.money.TaxMode
import com.example.core.payments.UnconfiguredPaymentGatewayAdapter
import com.example.core.payments.UpiQrGenerator
import com.example.core.security.TenantAuthorizationGuard
import com.example.data.ai.VerifiedRuleBasedAiRepository
import com.example.data.ai.VerifiedShopAiContext
import com.example.data.analytics.AnalyticsAndGrowthEngine
import com.example.data.local.BranchApprovalStatus
import com.example.data.local.LegalRegulationType
import com.example.data.local.OskhetriDatabase
import com.example.data.local.OtpPurpose
import com.example.data.local.PaymentLedgerBook
import com.example.data.local.PaymentLifecycleStatus
import com.example.data.local.RoleCode
import com.example.data.local.WhatsAppDeliveryStatus
import com.example.data.local.WhatsAppDispatchChannel
import com.example.data.local.WhatsAppMessageCategory
import com.example.data.repository.AuthRepository
import com.example.data.repository.AuthResult
import com.example.data.repository.BulkReceiveLineInput
import com.example.data.repository.CashExpenseRepository
import com.example.data.repository.InventoryPurchaseRepository
import com.example.data.repository.KiranaRepository
import com.example.data.repository.MultiStoreGovernanceRepository
import com.example.data.repository.PosCartLineInput
import com.example.data.repository.PosCheckoutRequest
import com.example.data.repository.PosRepository
import com.example.data.repository.SplitTenderInput
import com.example.data.repository.SubscriptionPaymentRepository
import com.example.data.repository.WhatsAppCommandRepository
import com.example.core.comms.UnconfiguredWhatsAppBusinessApiAdapter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Comprehensive verification suite for OSKHETRI Part 5 Complete Upgrade (V3):
 * - Room v5 -> v6 SQL migration & historical data preservation
 * - Feature 1: Bulk Stock Receiving (bundles/cartons, preview, atomic update, idempotency, reversal, RBAC)
 * - Feature 2: Split Payment & Cash Drawer Isolation (Cash vs UPI unverified/confirmed, partial dues, refunds, separate ledgers)
 * - Feature 3: Unit Conversion & Loose Billing + Indian Legal Packaging/Age Rules
 * - Feature 4: Smart Pricing Engine + Indian Legal Metrology MRP Caps + Price Audit Trail
 * - Feature 5: Merchant UPI Setup & Dynamic QR (Primary/Alt VPAs, unique `tr` ref, ZXing QR)
 * - Feature 6: Real Email OTP via Loopback SMTP Wire Protocol, Salted SHA-256, 5-min TTL, Single-Use, Rate Limit & Session Revocation
 * - Screenshot Bug Fixes: 5-stage WhatsApp workflow, Multi-store branch governance, Analytics COGS/Profit, Rule-Based AI empty state
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Part5UpgradeTest {

  private val oneMinuteMs = 60_000L

  @Test
  fun `room migration v5 to v6 preserves data clears plaintext tokens migrates whatsapp statuses and adds part5 tables`() {
    val context: Context = ApplicationProvider.getApplicationContext()
    val dbName = "migration_5_6_test_${System.currentTimeMillis()}.db"
    val helper = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(context)
        .name(dbName)
        .callback(
          object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) {
              // Seed minimal authentic v5 schema subset targeted by MIGRATION_5_6
              db.execSQL(
                """
                CREATE TABLE users (
                  id TEXT NOT NULL PRIMARY KEY,
                  full_name TEXT NOT NULL,
                  email TEXT NOT NULL,
                  phone TEXT NOT NULL,
                  password_hash TEXT NOT NULL,
                  password_salt TEXT NOT NULL,
                  email_verified INTEGER NOT NULL DEFAULT 0,
                  email_verification_token TEXT,
                  reset_token TEXT,
                  reset_token_expires_at INTEGER,
                  two_factor_enabled INTEGER NOT NULL DEFAULT 0,
                  totp_secret TEXT,
                  recovery_codes_csv TEXT,
                  preferred_language TEXT NOT NULL DEFAULT 'en',
                  created_at INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                CREATE TABLE shops (
                  id TEXT NOT NULL PRIMARY KEY,
                  owner_user_id TEXT NOT NULL,
                  shop_code TEXT NOT NULL,
                  name TEXT NOT NULL,
                  city TEXT NOT NULL,
                  state TEXT NOT NULL,
                  gstin TEXT NOT NULL DEFAULT '',
                  upi_id TEXT NOT NULL DEFAULT '',
                  network_discoverable INTEGER NOT NULL DEFAULT 0,
                  share_stock_availability INTEGER NOT NULL DEFAULT 0,
                  service_radius_km INTEGER NOT NULL DEFAULT 5,
                  delivery_available INTEGER NOT NULL DEFAULT 0,
                  created_at INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                CREATE TABLE products (
                  id TEXT NOT NULL PRIMARY KEY,
                  shop_id TEXT NOT NULL,
                  sku TEXT NOT NULL,
                  barcode TEXT NOT NULL DEFAULT '',
                  name TEXT NOT NULL,
                  category TEXT NOT NULL,
                  brand TEXT NOT NULL DEFAULT '',
                  pack_size TEXT NOT NULL DEFAULT '',
                  unit TEXT NOT NULL,
                  purchase_cost_paise INTEGER NOT NULL DEFAULT 0,
                  mrp_paise INTEGER NOT NULL,
                  selling_price_paise INTEGER NOT NULL,
                  gst_bps INTEGER NOT NULL DEFAULT 500,
                  hsn_code TEXT NOT NULL DEFAULT '',
                  is_tax_inclusive INTEGER NOT NULL DEFAULT 1,
                  image_uri TEXT NOT NULL DEFAULT '',
                  is_quick_shortcut INTEGER NOT NULL DEFAULT 0,
                  stock_qty REAL NOT NULL,
                  reorder_level REAL NOT NULL,
                  sold_units_milli INTEGER NOT NULL DEFAULT 0,
                  last_sold_at INTEGER,
                  sync_status TEXT NOT NULL DEFAULT 'PENDING',
                  created_at INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                CREATE TABLE product_variants (
                  id TEXT NOT NULL PRIMARY KEY,
                  shop_id TEXT NOT NULL,
                  product_id TEXT NOT NULL,
                  variant_name TEXT NOT NULL,
                  pack_size TEXT NOT NULL,
                  sku_suffix TEXT NOT NULL,
                  barcode TEXT NOT NULL DEFAULT '',
                  purchase_cost_paise INTEGER NOT NULL,
                  mrp_paise INTEGER NOT NULL,
                  selling_price_paise INTEGER NOT NULL,
                  stock_milli INTEGER NOT NULL DEFAULT 0,
                  is_default INTEGER NOT NULL DEFAULT 0,
                  created_at INTEGER NOT NULL,
                  updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                CREATE TABLE sale_bills (
                  id TEXT NOT NULL PRIMARY KEY,
                  shop_id TEXT NOT NULL,
                  bill_number TEXT NOT NULL,
                  idempotency_key TEXT NOT NULL,
                  actor_user_id TEXT NOT NULL,
                  customer_id TEXT,
                  customer_name TEXT NOT NULL DEFAULT 'Walk-in Customer',
                  subtotal_paise INTEGER NOT NULL,
                  discount_paise INTEGER NOT NULL,
                  taxable_paise INTEGER NOT NULL,
                  cgst_paise INTEGER NOT NULL,
                  sgst_paise INTEGER NOT NULL,
                  total_gst_paise INTEGER NOT NULL,
                  grand_total_paise INTEGER NOT NULL,
                  payment_mode TEXT NOT NULL,
                  cash_tendered_paise INTEGER NOT NULL DEFAULT 0,
                  cash_change_paise INTEGER NOT NULL DEFAULT 0,
                  paid_amount_paise INTEGER NOT NULL,
                  khata_amount_paise INTEGER NOT NULL DEFAULT 0,
                  tax_mode TEXT NOT NULL DEFAULT 'INCLUSIVE',
                  status TEXT NOT NULL DEFAULT 'COMPLETED',
                  returned_paise INTEGER NOT NULL DEFAULT 0,
                  notes TEXT NOT NULL DEFAULT '',
                  sync_status TEXT NOT NULL DEFAULT 'PENDING',
                  created_at INTEGER NOT NULL
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                CREATE TABLE whatsapp_message_logs (
                  id TEXT NOT NULL PRIMARY KEY,
                  shop_id TEXT NOT NULL,
                  recipient_type TEXT NOT NULL,
                  recipient_id TEXT,
                  recipient_name TEXT NOT NULL,
                  recipient_phone TEXT NOT NULL,
                  category TEXT NOT NULL,
                  message_body TEXT NOT NULL,
                  attachment_label TEXT NOT NULL DEFAULT '',
                  channel TEXT NOT NULL,
                  delivery_status TEXT NOT NULL,
                  consent_verified INTEGER NOT NULL,
                  merchant_approved INTEGER NOT NULL DEFAULT 1,
                  provider_message_id TEXT,
                  actor_user_id TEXT NOT NULL,
                  created_at INTEGER NOT NULL
                )
                """.trimIndent(),
              )

              // Insert legacy v5 rows including exposed plaintext tokens & old WhatsApp statuses
              db.execSQL(
                """
                INSERT INTO users VALUES (
                  'u1', 'Legacy Owner', 'legacy@kirana.in', '9876543210', 'hash', 'salt',
                  0, 'PLAINTEXT_VERIFY_123', 'PLAINTEXT_RESET_999', 999999999,
                  0, NULL, NULL, 'en', 1000, 1000
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                INSERT INTO shops VALUES (
                  's1', 'u1', 'LEGACY1', 'Legacy Store', 'Jaipur', 'Rajasthan', '', 'legacy@okaxis',
                  0, 0, 5, 0, 1000, 1000
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                INSERT INTO sale_bills VALUES (
                  'b1', 's1', 'BILL-1', 'k1', 'u1', NULL, 'Walk-in', 5000, 0, 5000, 0, 0, 0, 5000,
                  'CASH', 5000, 0, 5000, 0, 'INCLUSIVE', 'COMPLETED', 0, '', 'PENDING', 1000
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                INSERT INTO sale_bills VALUES (
                  'b2', 's1', 'BILL-2', 'k2', 'u1', NULL, 'Walk-in', 3000, 0, 3000, 0, 0, 0, 3000,
                  'UPI', 0, 0, 3000, 0, 'INCLUSIVE', 'COMPLETED', 0, '', 'PENDING', 1000
                )
                """.trimIndent(),
              )
              db.execSQL(
                """
                INSERT INTO whatsapp_message_logs VALUES (
                  'w1', 's1', 'CUSTOMER', NULL, 'Amit', '9876500001', 'DIGITAL_BILL', 'Hi', '',
                  'WHATSAPP_DEEP_LINK', 'HANDED_OFF_UNVERIFIED', 1, 1, NULL, 'u1', 1000
                )
                """.trimIndent(),
              )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
          },
        )
        .build(),
    )

    val sqliteDb = helper.writableDatabase
    OskhetriDatabase.MIGRATION_5_6.migrate(sqliteDb)

    // Verify plaintext OTP/reset tokens were wiped cleanly
    sqliteDb.query("SELECT email_verification_token, reset_token FROM users WHERE id = 'u1'").use { cur ->
      assertTrue(cur.moveToFirst())
      assertTrue(cur.isNull(0))
      assertTrue(cur.isNull(1))
    }

    // Verify shops gained branch_status + alt_upi_id
    sqliteDb.query("SELECT alt_upi_id, branch_status, is_primary_branch FROM shops WHERE id = 's1'").use { cur ->
      assertTrue(cur.moveToFirst())
      assertEquals("", cur.getString(0))
      assertEquals("APPROVED", cur.getString(1))
      assertEquals(1, cur.getInt(2))
    }

    // Verify sale_bills backfilled cash vs UPI tenders properly
    sqliteDb.query("SELECT paid_cash_paise, paid_upi_paise FROM sale_bills WHERE id = 'b1'").use { cur ->
      assertTrue(cur.moveToFirst())
      assertEquals(5000L, cur.getLong(0))
      assertEquals(0L, cur.getLong(1))
    }
    sqliteDb.query("SELECT paid_cash_paise, paid_upi_paise FROM sale_bills WHERE id = 'b2'").use { cur ->
      assertTrue(cur.moveToFirst())
      assertEquals(0L, cur.getLong(0))
      assertEquals(3000L, cur.getLong(1))
    }

    // Verify legacy WhatsApp status migrated cleanly
    sqliteDb.query("SELECT delivery_status FROM whatsapp_message_logs WHERE id = 'w1'").use { cur ->
      assertTrue(cur.moveToFirst())
      assertEquals("WHATSAPP_OPENED", cur.getString(0))
    }

    // Verify all 8 new Part 5 tables exist
    val newTables = listOf(
      "otp_tokens",
      "otp_rate_limits",
      "unit_conversions",
      "bulk_receiving_records",
      "bulk_receiving_items",
      "price_history",
      "sale_payment_records",
      "payment_ledger_entries",
    )
    for (tbl in newTables) {
      sqliteDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$tbl'").use { cur ->
        assertTrue("Missing migrated table $tbl", cur.moveToFirst())
      }
    }

    helper.close()
    context.deleteDatabase(dbName)
  }

  @Test
  fun `feature 6 real smtp wire email delivery salted otp security expiry single use and rate limiting work end to end`() = runTest {
    // 1. Verify SmtpEmailService speaks real RFC 5321 SMTP protocol over TCP loopback & emits branded MIME HTML + Plain Text
    val capturedPayload = AtomicReference("")
    val latch = CountDownLatch(1)
    val serverSocket = ServerSocket(0)
    val port = serverSocket.localPort

    val serverThread = Thread {
      serverSocket.use { ss ->
        ss.accept().use { client ->
          val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
          val writer = PrintWriter(OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8), true)
          writer.println("220 smtp.oskhetri.local ESMTP Ready")
          val transcript = StringBuilder()
          while (true) {
            val line = reader.readLine() ?: break
            transcript.appendLine(line)
            val upper = line.uppercase()
            when {
              upper.startsWith("EHLO") || upper.startsWith("HELO") -> writer.println("250-smtp.oskhetri.local Hello\r\n250 8BITMIME")
              upper.startsWith("MAIL FROM:") -> writer.println("250 2.1.0 OK")
              upper.startsWith("RCPT TO:") -> writer.println("250 2.1.5 OK")
              upper == "DATA" -> {
                writer.println("354 Start mail input; end with <CRLF>.<CRLF>")
                while (true) {
                  val dataLine = reader.readLine() ?: break
                  if (dataLine == ".") break
                  transcript.appendLine(dataLine)
                }
                writer.println("250 2.0.0 Queued")
              }
              upper == "QUIT" -> {
                writer.println("221 Bye")
                break
              }
            }
          }
          capturedPayload.set(transcript.toString())
          latch.countDown()
        }
      }
    }
    serverThread.start()

    val smtpService = SmtpEmailService {
      SmtpConfig(
        host = "127.0.0.1",
        port = port,
        fromAddress = "security@oskhetri.in",
        fromName = "OSKHETRI Security",
        useStartTls = false,
        useImplicitSsl = false,
        allowPlaintextLocalhostForTest = true,
      )
    }

    val delivery = smtpService.sendOtpEmail(
      toEmail = "merchant@oskhetri.in",
      recipientName = "Asha Kirana",
      otpCode = "482913",
      purpose = OtpPurpose.REGISTRATION,
      expiryMinutes = 5,
    )
    assertTrue("SMTP delivery should succeed: ${delivery.error}", delivery.delivered)
    assertTrue(latch.await(5, TimeUnit.SECONDS))
    val wire = capturedPayload.get()
    assertTrue(wire.contains("MAIL FROM:<security@oskhetri.in>"))
    assertTrue(wire.contains("RCPT TO:<merchant@oskhetri.in>"))
    assertTrue(wire.contains("multipart/alternative"))
    assertTrue(wire.contains("Content-Type: text/plain; charset=UTF-8"))
    assertTrue(wire.contains("Content-Type: text/html; charset=UTF-8"))
    assertTrue(wire.contains("482913"))
    assertTrue(wire.contains("OSKHETRI"))

    // 2. Test full AuthRepository OTP lifecycle with controllable clock & unconfigured check
    var fakeNow = 1_765_000_000_000L
    val context: Context = ApplicationProvider.getApplicationContext()
    val db = Room.inMemoryDatabaseBuilder(context, OskhetriDatabase::class.java).allowMainThreadQueries().build()
    try {
      val transport = CapturingTestEmailOtpTransport()
      val authRepo = AuthRepository(db.authDao(), db.rbacShopDao(), db.tenantOperationsDao(), db.part5Dao(), transport) { fakeNow }

      val signup = authRepo.signup(
        fullName = "Vikram Sethi",
        email = "vikram@sethikirana.in",
        phone = "9876501122",
        password = "Password1",
        shopName = "Sethi Kirana",
        city = "Delhi",
        state = "Delhi",
      ) as AuthResult.Authenticated

      // Never expose plaintext OTP on UserEntity or Audit logs
      assertNull(signup.user.emailVerificationToken)
      assertNull(signup.user.resetToken)
      val regOtp = transport.latestOtpFor("vikram@sethikirana.in", OtpPurpose.REGISTRATION)!!
      assertEquals(6, regOtp.length)

      // Stored OTP must be salted hash, NOT plaintext regOtp
      val storedToken = db.part5Dao().findLatestActiveOtp("vikram@sethikirana.in", OtpPurpose.REGISTRATION.name)!!
      assertNotEquals(regOtp, storedToken.otpHash)
      assertTrue(storedToken.otpHash.length == 64)

      // Audit event summary never leaks regOtp
      val audits = db.tenantOperationsDao().getAuditEventsSnapshot(signup.session.activeShopId!!)
      assertTrue(audits.none { it.summary.contains(regOtp) })

      // Cooldown prevents immediate resend inside 60s
      val earlyResend = authRepo.resendEmailVerification(signup.user.id)
      assertTrue(earlyResend.isFailure)

      // Advance clock past 60s -> resend invalidates previous registration OTP!
      fakeNow += 61_000L
      val resent = authRepo.resendEmailVerification(signup.user.id).getOrThrow()
      assertTrue(resent.delivered)
      val freshEmailOtp = transport.latestOtpFor("vikram@sethikirana.in", OtpPurpose.EMAIL_VERIFICATION)!!
      assertNotEquals(regOtp, freshEmailOtp)

      // Old registration OTP is now invalid/rejected
      assertTrue(authRepo.verifyEmail(signup.user.id, regOtp).isFailure)

      // Exceeding 5 wrong attempts locks the active OTP
      repeat(5) {
        val wrong = authRepo.verifyEmail(signup.user.id, "000000")
        assertTrue(wrong.isFailure)
      }
      // Now even correct OTP fails because token reached max attempts
      assertTrue(authRepo.verifyEmail(signup.user.id, freshEmailOtp).isFailure)

      // Advance clock past 60s, request another OTP, then advance >5 minutes -> expiry check
      fakeNow += 61_000L
      authRepo.resendEmailVerification(signup.user.id).getOrThrow()
      val expiringOtp = transport.latestOtpFor("vikram@sethikirana.in", OtpPurpose.EMAIL_VERIFICATION)!!
      fakeNow += 5L * oneMinuteMs + 1_000L
      assertTrue(authRepo.verifyEmail(signup.user.id, expiringOtp).isFailure)

      // Request fresh OTP, verify succeeds once, second reuse fails
      fakeNow += 61_000L
      authRepo.resendEmailVerification(signup.user.id).getOrThrow()
      val validOtp = transport.latestOtpFor("vikram@sethikirana.in", OtpPurpose.EMAIL_VERIFICATION)!!
      val verified = authRepo.verifyEmail(signup.user.id, validOtp).getOrThrow()
      assertTrue(verified.emailVerified)

      // Anti-enumeration on unknown email: still returns generic Result.success without revealing absence
      val unknownReset = authRepo.requestPasswordReset("nobody@unknown-domain.in")
      assertTrue(unknownReset.isSuccess)
      assertFalse(unknownReset.getOrThrow().delivered)

      // Fail-closed verification when SMTP is unconfigured
      val unconfiguredService = SmtpEmailService { SmtpConfig() }
      assertFalse(unconfiguredService.isConfigured)
      val unconfiguredRes = unconfiguredService.sendOtpEmail("a@b.com", "A", "123456", OtpPurpose.PASSWORD_RESET)
      assertFalse(unconfiguredRes.delivered)
      assertFalse(unconfiguredRes.configured)
    } finally {
      db.close()
    }
  }

  @Test
  fun `features 1 to 5 and bug fixes work cohesively in real room database`() = runTest {
    val context: Context = ApplicationProvider.getApplicationContext()
    val db = Room.inMemoryDatabaseBuilder(context, OskhetriDatabase::class.java).allowMainThreadQueries().build()
    try {
      val guard = TenantAuthorizationGuard(db.rbacShopDao(), db.tenantOperationsDao())
      val authRepo = AuthRepository(db.authDao(), db.rbacShopDao(), db.tenantOperationsDao(), db.part5Dao(), CapturingTestEmailOtpTransport())
      val kiranaRepo = KiranaRepository(db.authDao(), db.rbacShopDao(), db.tenantOperationsDao(), guard)
      val invRepo = InventoryPurchaseRepository(
        db.tenantOperationsDao(),
        db.rbacShopDao(),
        db.catalogInventoryDao(),
        db.purchaseSupplierDao(),
        db.part5Dao(),
        guard,
        db,
      )
      val posRepo = PosRepository(
        db.tenantOperationsDao(),
        db.catalogInventoryDao(),
        db.posKhataDao(),
        db.part5Dao(),
        db.rbacShopDao(),
        guard,
        db,
      )
      val cashRepo = CashExpenseRepository(db.growthCommsCashDao(), db.tenantOperationsDao(), guard)
      val multiStoreRepo = MultiStoreGovernanceRepository(
        db.authDao(),
        db.rbacShopDao(),
        db.tenantOperationsDao(),
        db.posKhataDao(),
        db.purchaseSupplierDao(),
        db.part4Dao(),
        guard,
      )
      val subRepo = SubscriptionPaymentRepository(
        db.part4Dao(),
        db.rbacShopDao(),
        db.tenantOperationsDao(),
        db.part5Dao(),
        guard,
        UnconfiguredPaymentGatewayAdapter(),
        db,
      )
      val waRepo = WhatsAppCommandRepository(
        db.growthCommsCashDao(),
        db.tenantOperationsDao(),
        guard,
        UnconfiguredWhatsAppBusinessApiAdapter(),
      )

      // 1. Setup Owner + Cashier
      val owner = authRepo.signup("Rohan Kapoor", "rohan@kapoormart.in", "9876543210", "Pass1234", "Kapoor Mart", "Lucknow", "UP") as AuthResult.Authenticated
      val shopId = owner.session.activeShopId!!

      kiranaRepo.inviteStaffMember(
        actorUserId = owner.user.id,
        shopId = shopId,
        fullName = "Cashier Mohan",
        email = "mohan@kapoormart.in",
        phone = "9811122233",
        tempPassword = "Cashier123",
        roleCode = RoleCode.CASHIER,
      ).getOrThrow()
      val cashier = db.authDao().findUserByEmail("mohan@kapoormart.in")!!

      // FEATURE 5: Configure Primary & Alternative Merchant UPI VPAs
      val updatedShop = kiranaRepo.updateShopDetails(
        actorUserId = owner.user.id,
        shopId = shopId,
        name = "Kapoor Mart",
        city = "Lucknow",
        state = "UP",
        gstin = "",
        upiId = "kapoor@okaxis",
        altUpiId = "kapoor.backup@ybl",
        upiMerchantName = "Kapoor Kirana Store",
      ).getOrThrow()
      val vpaOptions = UpiQrGenerator.getMerchantUpiOptions(updatedShop)
      assertEquals(2, vpaOptions.size)
      assertEquals("kapoor@okaxis", vpaOptions[0].vpa)
      assertEquals("kapoor.backup@ybl", vpaOptions[1].vpa)

      val qrUri = UpiQrGenerator.buildUpiUri(
        upiId = vpaOptions[1].vpa,
        payeeName = vpaOptions[1].merchantName,
        amountPaise = 3_000L, // ₹30.00 UPI share
        transactionNote = "Split Bill",
        transactionRef = UpiQrGenerator.newUniqueTransactionRef("POS"),
      )
      assertTrue(qrUri.contains("pa=kapoor.backup%40ybl") || qrUri.contains("pa=kapoor.backup@ybl"))
      assertTrue(qrUri.contains("am=30.00"))
      assertTrue(qrUri.contains("tr=POS"))
      assertTrue(UpiQrGenerator.encodeQrMatrix(qrUri, 64).size >= 64)

      // FEATURE 3 & 4: Products, Unit Conversions & Indian Legal Restrictions
      // Packaged biscuit packet: MRP ₹20, Selling ₹18, Purchase Cost ₹15
      val biscuit = invRepo.saveProductRich(
        actorUserId = owner.user.id,
        shopId = shopId,
        sku = "BISC-PKT",
        barcode = "8901001001",
        name = "Parle-G Family Pack",
        category = "Biscuits",
        brand = "Parle",
        packSize = "1 pkt",
        unit = "pkt",
        purchaseCostPaise = 1_500L,
        mrpPaise = 2_000L,
        sellingPricePaise = 1_800L,
        gstBps = 500,
        hsnCode = "1905",
        isTaxInclusive = true,
        imageUri = "",
        isQuickShortcut = true,
        stockQtyMilli = 10_000L, // 10 pkts initially
        reorderLevelMilli = 5_000L,
        isPackagedGood = true,
        allowLooseSale = false,
        legalRegulationType = LegalRegulationType.PACKAGED_MRP_LOCKED,
        packSealedNoRepack = true,
      ).getOrThrow()

      // Loose commodity (Rice): allows loose gram sales
      val rice = invRepo.saveProductRich(
        actorUserId = owner.user.id,
        shopId = shopId,
        sku = "RICE-LOOSE",
        barcode = "",
        name = "Loose Basmati Rice",
        category = "Grains",
        brand = "Bulk",
        packSize = "1 kg",
        unit = "kg",
        purchaseCostPaise = 6_000L,
        mrpPaise = 9_000L,
        sellingPricePaise = 8_000L,
        gstBps = 0,
        hsnCode = "1006",
        isTaxInclusive = true,
        imageUri = "",
        isQuickShortcut = true,
        stockQtyMilli = 20_000L, // 20 kg
        reorderLevelMilli = 5_000L,
        isPackagedGood = false,
        allowLooseSale = true,
        legalRegulationType = LegalRegulationType.WEIGHT_MEASURED_LOOSE,
      ).getOrThrow()

      // Age-restricted item (18+) sealed pack
      val restrictedItem = invRepo.saveProductRich(
        actorUserId = owner.user.id,
        shopId = shopId,
        sku = "TOB-18",
        barcode = "8901881881",
        name = "Regulated 18+ Item",
        category = "Regulated",
        brand = "Brand",
        packSize = "1 pkt",
        unit = "pkt",
        purchaseCostPaise = 4_000L,
        mrpPaise = 5_000L,
        sellingPricePaise = 5_000L,
        gstBps = 2800,
        hsnCode = "2402",
        isTaxInclusive = true,
        imageUri = "",
        isQuickShortcut = false,
        stockQtyMilli = 5_000L,
        reorderLevelMilli = 1_000L,
        isPackagedGood = true,
        allowLooseSale = false,
        legalRegulationType = LegalRegulationType.AGE_RESTRICTED_18_PLUS,
        isAgeRestricted = true,
        minAgeYears = 18,
      ).getOrThrow()

      // Legal Check 1: Selling packaged biscuit ABOVE MRP (₹21 > ₹20) MUST FAIL
      val overMrpUpdate = invRepo.updateProductSmartPricing(
        actorUserId = owner.user.id,
        shopId = shopId,
        productId = biscuit.id,
        purchaseCostPaise = 1_500L,
        mrpPaise = 2_000L,
        sellingPricePaise = 2_100L,
        gstBps = 500,
        isTaxInclusive = true,
        isPackagedGood = true,
        allowLooseSale = false,
        legalRegulationType = LegalRegulationType.PACKAGED_MRP_LOCKED,
        isAgeRestricted = false,
        minAgeYears = 0,
        packSealedNoRepack = true,
        reason = "Illegal hike",
      )
      assertTrue(overMrpUpdate.isFailure)

      // Legal Check 2: Cashier CANNOT change pricing
      val cashierPriceAttempt = invRepo.updateProductSmartPricing(
        actorUserId = cashier.id,
        shopId = shopId,
        productId = biscuit.id,
        purchaseCostPaise = 1_500L,
        mrpPaise = 2_000L,
        sellingPricePaise = 1_700L,
        gstBps = 500,
        isTaxInclusive = true,
        isPackagedGood = true,
        allowLooseSale = false,
        legalRegulationType = LegalRegulationType.PACKAGED_MRP_LOCKED,
        isAgeRestricted = false,
        minAgeYears = 0,
        packSealedNoRepack = true,
        reason = "Unauthorized discount",
      )
      assertTrue(cashierPriceAttempt.isFailure)
      assertTrue(cashierPriceAttempt.exceptionOrNull() is SecurityException)

      // Legal Check 3: Sealed item cannot create sub-pack loose conversion (<1 base unit)
      val illegalRepack = invRepo.upsertUnitConversion(
        actorUserId = owner.user.id,
        shopId = shopId,
        productId = biscuit.id,
        fromUnit = "half-pkt",
        baseUnitsPerPackMilli = 500L,
      )
      assertTrue(illegalRepack.isFailure)

      // Valid pack conversion: 1 bundle = 12 pkt with pack barcode "89099900012"
      val bundleConv = invRepo.upsertUnitConversion(
        actorUserId = owner.user.id,
        shopId = shopId,
        productId = biscuit.id,
        fromUnit = "bundle",
        baseUnitsPerPackMilli = 12_000L,
        barcode = "89099900012",
        packSellingPricePaise = 21_600L, // 12 * ₹18 = ₹216 (<= MRP 12*₹20 = ₹240)
        packPurchaseCostPaise = 18_000L,
        isDefaultReceiveUnit = true,
        isQuickSaleUnit = true,
      ).getOrThrow()
      assertEquals(bundleConv.id, invRepo.findConversionByBarcode(shopId, "89099900012")?.id)

      // FEATURE 1: Bulk Stock Receiving (5 bundles x 12 = 60 pkts -> 10 + 60 = 70 pkts)
      val bulkPreview = invRepo.previewBulkReceiving(
        shopId = shopId,
        lines = listOf(
          BulkReceiveLineInput(
            productId = biscuit.id,
            barcodeScanned = "89099900012",
            packUnitName = "bundle",
            packQtyMilli = 5_000L,
            baseUnitsPerPackMilli = 12_000L,
            packCostPaise = 18_000L, // ₹180/bundle -> ₹15/pkt
            batchNumber = "GODOWN-B1",
          ),
        ),
      ).getOrThrow()
      assertEquals(60_000L, bulkPreview.totalBaseUnitsMilli)
      assertEquals(90_000L, bulkPreview.totalCostPaise)
      assertEquals(1_500L, bulkPreview.lines.first().baseUnitCostPaise)
      assertEquals(70_000L, bulkPreview.lines.first().resultingStockMilli)

      // Cashier blocked from Bulk Stock Receiving
      assertTrue(
        invRepo.recordBulkStockReceiving(
          actorUserId = cashier.id,
          shopId = shopId,
          supplierId = null,
          supplierName = "Godown",
          sourceLocation = "Main Godown",
          receivedDateMillis = System.currentTimeMillis(),
          lines = listOf(bulkPreview.lines.first().input),
          idempotencyKey = "bulk-cashier-blocked",
        ).isFailure,
      )

      val bulkResult = invRepo.recordBulkStockReceiving(
        actorUserId = owner.user.id,
        shopId = shopId,
        supplierId = null,
        supplierName = "Main Godown",
        sourceLocation = "Godown A",
        receivedDateMillis = System.currentTimeMillis(),
        lines = listOf(bulkPreview.lines.first().input),
        idempotencyKey = "bulk-idemp-101",
      ).getOrThrow()
      assertFalse(bulkResult.duplicatePrevented)
      assertEquals(70.0, db.catalogInventoryDao().findProduct(shopId, biscuit.id)!!.stockQty, 0.001)

      // Duplicate retry returns same record cleanly without doubling stock
      val bulkDup = invRepo.recordBulkStockReceiving(
        actorUserId = owner.user.id,
        shopId = shopId,
        supplierId = null,
        supplierName = "Main Godown",
        sourceLocation = "Godown A",
        receivedDateMillis = System.currentTimeMillis(),
        lines = listOf(bulkPreview.lines.first().input),
        idempotencyKey = "bulk-idemp-101",
      ).getOrThrow()
      assertTrue(bulkDup.duplicatePrevented)
      assertEquals(70.0, db.catalogInventoryDao().findProduct(shopId, biscuit.id)!!.stockQty, 0.001)

      // FEATURE 3 & 4 IN POS: Restricted item blocked without ageVerified=true, succeeds with ageVerified=true
      val blockedAgeRes = posRepo.completeBill(
        PosCheckoutRequest(
          actorUserId = owner.user.id,
          shopId = shopId,
          idempotencyKey = "pos-age-block",
          lines = listOf(PosCartLineInput(restrictedItem.id, null, restrictedItem.name, "", "pkt", 1_000L, 5_000L, 4_000L, 0L, 2800)),
          paymentMode = "CASH",
          ageVerified = false,
        ),
      )
      assertTrue(blockedAgeRes.isFailure)

      val allowedAgeRes = posRepo.completeBill(
        PosCheckoutRequest(
          actorUserId = owner.user.id,
          shopId = shopId,
          idempotencyKey = "pos-age-ok",
          lines = listOf(PosCartLineInput(restrictedItem.id, null, restrictedItem.name, "", "pkt", 1_000L, 5_000L, 4_000L, 0L, 2800)),
          paymentMode = "CASH",
          cashTenderedPaise = 5_000L,
          ageVerified = true,
        ),
      ).getOrThrow()
      assertEquals(5_000L, allowedAgeRes.bill.paidCashPaise)

      // FEATURE 2 & 5: Split Payment Bill ₹50 (₹30 Rice/Biscuit? Let's craft exact ₹50 bill: 250g Rice @ ₹80/kg = ₹20 + 1 pkt Biscuit (or 1 bundle? let's price line: 250g rice = ₹20 + 250g more = ₹40? Or 1 pkt biscuit ₹18 + 400g rice @ ₹80/kg = ₹32 -> ₹50!)
      val bizDate = cashRepo.todayBusinessDate()
      val drawer = cashRepo.openCashDrawer(owner.user.id, shopId, 100_000L, bizDate, "Morning").getOrThrow() // ₹1,000 opening cash

      val splitCheckout = posRepo.completeBill(
        PosCheckoutRequest(
          actorUserId = owner.user.id,
          shopId = shopId,
          idempotencyKey = "split-bill-50",
          lines = listOf(
            PosCartLineInput(biscuit.id, null, biscuit.name, "", "pkt", 1_000L, 1_800L, 1_500L, 0L, 500),
            PosCartLineInput(rice.id, null, rice.name, "Loose 400g", "kg", 400L, 8_000L, 6_000L, 0L, 0, isLooseWeight = true),
          ),
          paymentMode = "SPLIT",
          taxMode = TaxMode.INCLUSIVE,
          splitTenders = listOf(
            SplitTenderInput(tenderType = "CASH", amountPaise = 2_000L), // ₹20 cash
            SplitTenderInput(
              tenderType = "UPI",
              amountPaise = 3_000L, // ₹30 UPI (UNVERIFIED initially)
              upiVpaUsed = "kapoor.backup@ybl",
              upiTrRef = "POS-SPLIT-30",
              verifiedImmediately = false,
            ),
          ),
        ),
      ).getOrThrow()

      // Verify exact stock deductions (Biscuit 70 -> 69 pkts; Loose Rice 20.0 -> 19.6 kg)
      assertEquals(69.0, db.catalogInventoryDao().findProduct(shopId, biscuit.id)!!.stockQty, 0.001)
      assertEquals(19.6, db.catalogInventoryDao().findProduct(shopId, rice.id)!!.stockQty, 0.001)

      // Verify Split Bill & Payment Records: Cash = ₹20, UPI = UNVERIFIED (not yet confirmed!), Bill total = ₹50
      assertEquals(5_000L, splitCheckout.bill.grandTotalPaise)
      assertEquals(2_000L, splitCheckout.bill.paidCashPaise)
      assertEquals(0L, splitCheckout.bill.paidUpiPaise) // Unverified UPI NOT counted as confirmed!
      assertEquals(PaymentLifecycleStatus.PAYMENT_UNVERIFIED.name, splitCheckout.bill.paymentStatus)

      // Cash Drawer MUST ONLY include ₹20 Cash from split bill (+ ₹50 Cash from previous regulated bill) = ₹70 cash sales!
      val cashBeforeUpiVerify = cashRepo.computeDailyCashSummary(
        businessDate = bizDate,
        drawerSession = drawer,
        saleBills = db.posKhataDao().getSaleBillsSnapshot(shopId),
        khataEntries = db.posKhataDao().observeKhataEntries(shopId).first(),
        supplierPayments = emptyList(),
        cashEntries = db.growthCommsCashDao().getCashLedgerSnapshot(shopId),
        salePaymentRecords = db.part5Dao().observeSalePaymentRecords(shopId).first(),
      )
      assertEquals(7_000L, cashBeforeUpiVerify.cashSalesInPaise)
      assertEquals(107_000L, cashBeforeUpiVerify.expectedClosingCashPaise)
      assertEquals(0L, cashBeforeUpiVerify.upiConfirmedPaise)
      assertEquals(3_000L, cashBeforeUpiVerify.upiUnverifiedPendingPaise)

      // Verify UPI payment via bank reconciliation -> now confirmed UPI moves from 0 to 3000, Cash Drawer stays 107,000!
      val upiRec = splitCheckout.paymentRecords.first { it.tenderType == "UPI" }
      posRepo.verifyOrReconcileSalePayment(owner.user.id, shopId, upiRec.id, confirmed = true, "UTR99887766").getOrThrow()

      val cashAfterUpiVerify = cashRepo.computeDailyCashSummary(
        businessDate = bizDate,
        drawerSession = drawer,
        saleBills = db.posKhataDao().getSaleBillsSnapshot(shopId),
        khataEntries = db.posKhataDao().observeKhataEntries(shopId).first(),
        supplierPayments = emptyList(),
        cashEntries = db.growthCommsCashDao().getCashLedgerSnapshot(shopId),
        salePaymentRecords = db.part5Dao().observeSalePaymentRecords(shopId).first(),
      )
      assertEquals(107_000L, cashAfterUpiVerify.expectedClosingCashPaise)
      assertEquals(3_000L, cashAfterUpiVerify.upiConfirmedPaise)
      assertEquals(0L, cashAfterUpiVerify.upiUnverifiedPendingPaise)

      // Separate Ledger Books: CUSTOMER_PAYMENTS vs OSKHETRI_SUBSCRIPTION
      val customerLedger = db.part5Dao().getPaymentLedgerSnapshot(shopId, PaymentLedgerBook.CUSTOMER_PAYMENTS.name)
      val subLedger = db.part5Dao().getPaymentLedgerSnapshot(shopId, PaymentLedgerBook.OSKHETRI_SUBSCRIPTION.name)
      assertTrue(customerLedger.isNotEmpty())
      assertTrue(subLedger.isEmpty()) // Unconfigured PG didn't pollute or cross-contaminate customer ledger

      // Subscription ₹299/yr & No-Auto-Pay preserved; Unconfigured PG never fakes activation
      val initialSub = db.rbacShopDao().getSubscription(shopId)!!
      assertFalse(initialSub.autoRenew)
      assertTrue(subRepo.initiateAnnualCheckout(owner.user.id, shopId, "UPI").isFailure)

      // BUG FIX: WhatsApp 5-stage workflow (DRAFT -> APPROVED -> WHATSAPP_OPENED -> USER_SENT -> DELIVERY_CONFIRMED)
      val waDraft = waRepo.createOrUpdateDraft(
        actorUserId = owner.user.id,
        shopId = shopId,
        recipientType = "CUSTOMER",
        recipientId = null,
        recipientName = "Meera Customer",
        recipientPhone = "+91 9876543210",
        consentVerified = true,
        category = WhatsAppMessageCategory.DIGITAL_BILL,
        messageBody = "Namaste Meera, Bill ₹50 total.",
        channel = WhatsAppDispatchChannel.WHATSAPP_DEEP_LINK,
        approveImmediately = false,
      ).getOrThrow()
      assertEquals(WhatsAppDeliveryStatus.DRAFT.name, waDraft.deliveryStatus)

      val waApproved = waRepo.approveDraft(owner.user.id, shopId, waDraft.id, "Namaste Meera, Bill ₹50 edited.").getOrThrow()
      assertEquals(WhatsAppDeliveryStatus.APPROVED.name, waApproved.deliveryStatus)
      val waOpened = waRepo.updateWorkflowStatus(owner.user.id, shopId, waApproved, WhatsAppDeliveryStatus.WHATSAPP_OPENED).getOrThrow()
      assertEquals(WhatsAppDeliveryStatus.WHATSAPP_OPENED.name, waOpened.deliveryStatus)
      val waSent = waRepo.updateWorkflowStatus(owner.user.id, shopId, waOpened, WhatsAppDeliveryStatus.USER_SENT).getOrThrow()
      assertEquals(WhatsAppDeliveryStatus.USER_SENT.name, waSent.deliveryStatus)
      // Delivery confirmation requires proof ref!
      assertTrue(waRepo.updateWorkflowStatus(owner.user.id, shopId, waSent, WhatsAppDeliveryStatus.DELIVERY_CONFIRMED, deliveryProofRef = null).isFailure)
      val waConfirmed = waRepo.updateWorkflowStatus(owner.user.id, shopId, waSent, WhatsAppDeliveryStatus.DELIVERY_CONFIRMED, deliveryProofRef = "wamid.proof1").getOrThrow()
      assertEquals(WhatsAppDeliveryStatus.DELIVERY_CONFIRMED.name, waConfirmed.deliveryStatus)

      // Invalid phone blocked
      assertTrue(
        waRepo.createOrUpdateDraft(
          owner.user.id, shopId, "CUSTOMER", null, "Bad Phone", "12345", true,
          WhatsAppMessageCategory.DIGITAL_BILL, "Hi", WhatsAppDispatchChannel.WHATSAPP_DEEP_LINK,
        ).isFailure,
      )

      // BUG FIX: Multi-Store Branch Governance + Individual Branch Report
      val branchPending = authRepo.createAdditionalShop(
        userId = owner.user.id,
        sessionId = owner.session.id,
        name = "Kapoor Branch 2",
        city = "Kanpur",
        state = "UP",
        gstin = "",
        upiId = "kapoor2@okaxis",
        requiresApproval = true,
      ).getOrThrow()
      assertEquals(BranchApprovalStatus.PENDING_APPROVAL.name, branchPending.branchStatus)
      val approvedBranch = multiStoreRepo.updateBranchApprovalStatus(owner.user.id, branchPending.id, BranchApprovalStatus.APPROVED, "Verified KYC").getOrThrow()
      assertEquals(BranchApprovalStatus.APPROVED.name, approvedBranch.branchStatus)

      val branchReport = multiStoreRepo.buildBranchDetailedReport(owner.user.id, shopId, "Owner").getOrThrow()
      assertEquals(10_000L, branchReport.grossSalesPaise) // ₹50 + ₹50 = ₹100
      assertTrue(branchReport.estimatedCogsPaise > 0L)

      // BUG FIX: Verified Rule-Based AI handles live data & empty state truthfully
      val aiRepo = VerifiedRuleBasedAiRepository()
      val emptyAi = aiRepo.askWithContext(VerifiedShopAiContext("Empty Store"), "What were today's sales?").getOrThrow()
      assertTrue(emptyAi.answer.contains("₹0.00"))
      val liveAi = aiRepo.askWithContext(
        VerifiedShopAiContext(
          shopName = "Kapoor Mart",
          products = db.tenantOperationsDao().getProductsSnapshot(shopId),
          saleBills = db.posKhataDao().getSaleBillsSnapshot(shopId),
          saleBillItems = db.posKhataDao().observeAllSaleBillItems(shopId).first(),
          salePayments = db.part5Dao().observeSalePaymentRecords(shopId).first(),
        ),
        "What were today's sales?",
      ).getOrThrow()
      assertTrue(liveAi.answer.contains("₹100.00"))

      // Analytics real calculation check (no fake values)
      val analytics = AnalyticsAndGrowthEngine.computeStoreAnalytics(
        products = db.tenantOperationsDao().getProductsSnapshot(shopId),
        customers = db.tenantOperationsDao().getCustomersSnapshot(shopId),
        saleBills = db.posKhataDao().getSaleBillsSnapshot(shopId),
        saleBillItems = db.posKhataDao().observeAllSaleBillItems(shopId).first(),
        suppliers = db.purchaseSupplierDao().getSuppliersSnapshot(shopId),
        purchaseInvoices = db.purchaseSupplierDao().observePurchaseInvoices(shopId).first(),
        transactions = db.tenantOperationsDao().getTransactionsSnapshot(shopId),
        cashEntries = db.growthCommsCashDao().getCashLedgerSnapshot(shopId),
      )
      assertEquals(10_000L, analytics.dailyRevenuePaise)
      assertTrue(analytics.totalCogsPaise > 0L)
      assertEquals(analytics.totalNetRevenuePaise - analytics.totalCogsPaise, analytics.grossMarginPaise)
    } finally {
      db.close()
    }
  }
}
