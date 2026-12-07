# OSKHETRI Architecture Documentation (Part 5 Complete Upgrade V3)

## 1. Architectural Overview
OSKHETRI extends its offline-first Kotlin + Jetpack Compose + Material 3 + Room + Repository architecture for Part 5 V3 while preserving all Part 1–4 modules, existing user data (`MIGRATION_5_6`), and non-Firebase local-first reliability.

```
MainActivity (Edge-to-Edge DI Boundary + ViewModel Factory)
  └── OskhetriApp (Responsive BoxWithConstraints + Auth Gate + NavHost + CompositionLocal i18n)
        ├── AuthScreen (Signup, Login, Email OTP Verification, 2FA TOTP, Forgot/Reset Password)
        └── WorkspaceShell (Desktop Sidebar | Tablet Rail | Mobile BottomNav + More Drawer + 11-Language Switcher + Read-Only Expiry Banner)
              ├── OskhetriViewModel (StateFlow + reactive tenant-scoped streams + Read-Only expiry guard)
              ├── AuthRepository & SmtpEmailService & OtpSecurityManager (PBKDF2-HMAC-SHA256, SHA-256 Sessions, Real Email OTP over TLS/STARTTLS SMTP)
              ├── PosRepository & PricingComplianceEngine & UnitConversionEngine (Bulk Receiving, Loose Billing, MRP Lock, Regulated Goods Gate, Split Payment, Primary/Alt UPI QR, Cash Drawer Isolation)
              ├── KhataRepository, InventoryPurchaseRepository, CustomerGrowthRepository, CashExpenseRepository
              ├── WhatsAppCommandRepository & WhatsAppPlatformAdapter (5-Stage Approval/Share/PDF Workflow + E.164/India Mobile Validation)
              ├── SharedBarcodeNetworkRepository & KiranaNetworkRepository (Public Catalog, SSRF-Safe Adapter, Dual-Approved Stock Exchange)
              ├── MultiStoreGovernanceRepository (Consolidated & Individual Branch Reports, Branch Creation Approval, RBAC Staff Auditing)
              ├── SubscriptionPaymentRepository & PaymentGatewayAdapter (30-Day Trial, ₹299/yr No-Auto-Pay, Separated Customer vs Subscription Ledgers)
              ├── AnalyticsAndGrowthEngine & VerifiedRuleBasedAiRepository (Real P&L/COGS/Margin/Khata/Inventory + Confirmation-Gated AI)
              ├── KiranaRepository (RBAC Authorization, Audit Trail Filter/Sort, Sync Queue, JSON Backup v6/Restore)
              └── OskhetriDatabase (Room SQLite v6, 48 Entities + MIGRATION_5_6 + DataStore Preferences)
```

## 2. Part 5 Modules & Security Safeguards
- **Real Email OTP & Auth Hardening (`AuthRepository`, `SmtpEmailService`, `OtpSecurityManager`)**: Eliminates all plaintext OTP/token storage on `users`. Generates cryptographically secure 6-digit OTPs persisted as salted SHA-256 hashes in `otp_tokens` with purpose isolation (`REGISTRATION_EMAIL_VERIFICATION`, `PASSWORD_RESET`, `EMAIL_CHANGE`), 5-minute TTL, single-use enforcement, automatic invalidation on resend, 60-second resend cooldown, 5-attempt lockout, per-email/IP sliding-window rate limits (`otp_rate_limits`), full session revocation on password reset, and generic anti-enumeration responses. Uses pure JVM `Socket`/`SSLSocketFactory` RFC 5321/3207/4954 SMTP delivery with multipart OSKHETRI plain-text + HTML templates and fails closed when `SMTP_*` Secrets are unconfigured.
- **Bulk Stock Receiving (`InventoryPurchaseRepository`)**: Supports godown-to-store carton/bundle receipts (`5 bundles x 12 = 60 packets`), multi-product entries, supplier/cost/date tracking, stock-update previews, post-receipt correction adjustments, `(shop_id, idempotency_key)` duplicate prevention, RBAC authorization (`inventory:write`), and append-only audit logs.
- **Unit Conversion, Loose Billing & Legal Compliance (`UnitConversionEngine`, `PricingComplianceEngine`)**: Configures product-wise pack/bundle/carton/piece/weight/volume conversions (`unit_conversions`), base-unit inventory deductions, loose quantity billing, quick-sale shortcuts, Indian Legal Metrology maximum-MRP lock for packaged retail goods (`sellingPricePaise <= mrpPaise`), sealed-pack anti-repackaging blocks for tobacco/infant nutrition/regulated items, and mandatory 18+ age verification for age-restricted categories.
- **Smart Pricing Engine (`PosRepository`, `PricingComplianceEngine`)**: Tracks `purchase_cost_paise`, `mrp_paise`, `selling_price_paise`, GST %, HSN codes, net profit, margin %, and authorized store/variant price changes inside immutable `price_history` records.
- **Split Payment, Cash Drawer Isolation & Merchant UPI QR (`PosRepository`)**: Splits any bill across Cash + Primary/Alt UPI + Khata (`sale_payment_records`), generates exact-amount ZXing UPI QR strings (`upi://pay?...&tr=...`) for Primary or Alternative store VPAs, records selected VPA and transaction reference, adds **only physical cash** to `cash_ledger_entries` / `cash_drawer_sessions`, keeps unverified UPI in `PENDING_RECONCILIATION`, and separates `PaymentLedgerBook.CUSTOMER_PAYMENTS` from `PaymentLedgerBook.OSKHETRI_SUBSCRIPTION` in `payment_ledger_entries`.
- **Analytics, Kirana AI, WhatsApp & Multi-Store Governance**: Computes live sales, returns, COGS, gross margin, expenses, estimated net profit, Khata receivables, supplier dues, inventory valuation, and slow-moving stock from SQLite; replaces synthetic "Verified DB" labels with genuine integrity flags; enforces 5-stage WhatsApp state tracking (`DRAFT`, `APPROVED`, `WHATSAPP_OPENED`, `USER_SENT`, `DELIVERY_CONFIRMED`) with Android share/PDF export; and supports `PENDING_APPROVAL` branch workflows plus `BranchDetailedReport`.
