# OSKHETRI — Kirana Business Operating System (Part 5 Complete Upgrade V3)

India-first offline-first Kirana Business Operating System built with Kotlin, Jetpack Compose, Material 3, Room SQLite (`v6`, 48 tables), DataStore Preferences, CameraX, ML Kit Barcode Scanning, ZXing, OkHttp, and Coil.

## Part 1–5 Capabilities
- **Strict 6-Color Design System & 11-Language Typography**: Graphite (`#202522`), Warm White (`#F7F7F4`), Emerald (`#287A57`), Charcoal (`#252A27`), Neutral Grey (`#777F79`), Border (`#E5E8E4`) paired with bundled **Inter** and **Noto Sans** Unicode `.ttf` fonts for English, Hindi, Odia, Bengali, Marathi, Gujarati, Punjabi, Tamil, Telugu, Kannada, and Malayalam.
- **Smart POS, Loose Billing & Split Payment**: CameraX + ML Kit barcode scanning, configurable product unit conversions (`bundle`, `carton`, `packet`, `piece`, `kg`, `g`, `l`, `ml`), loose quantity & quick-sale buttons, multi-tender **Split Payment** (e.g. ₹50 bill = ₹20 Cash + ₹30 UPI) with partial payments, refunds, and strict **Cash Drawer** isolation (only physical cash touches the drawer; unverified UPI stays pending bank reconciliation).
- **Bulk Stock Receiving & Smart Pricing Engine**: Godown-to-store bulk receiving (`5 bundles x 12 = 60 base units`) with previews, multi-item entries, idempotent atomic stock increments, supplier/cost/date tracking, RBAC enforcement, purchase-cost/MRP/margin/tax history (`price_history`), Indian Legal Metrology MRP ceiling enforcement, and Indian regulated-goods packaging & 18+ age verification gates.
- **Merchant UPI Setup & Dynamic QR**: Store-level Primary & Alternative Merchant UPI IDs, exact-amount ZXing QR codes, unique transaction references, and selected VPA recording — keeping unpaid/unverified UPI strictly in pending reconciliation until authorized confirmation.
- **Real Email OTP & Zero-Exposure Auth**: Cryptographically secure 6-digit OTPs scoped by purpose (`REGISTRATION_EMAIL_VERIFICATION`, `PASSWORD_RESET`, `EMAIL_CHANGE`), RFC 5321/STARTTLS SMTP delivery (`SmtpEmailService`) with OSKHETRI plain-text + HTML MIME templates, hashed OTP persistence, 5-minute TTL, single-use & resend invalidation, 60s cooldown, 5-attempt lockout, rate limiting, and anti-enumeration responses. Live SMTP delivery requires configuring `SMTP_*` keys in AI Studio Secrets / `.env` (fails closed when unconfigured).
- **Multi-Store, RBAC, Analytics, Kirana AI & WhatsApp Workflow**: Branch creation/owner approval, individual store reports (`BranchDetailedReport`), stock transfers, strict `OWNER`/`MANAGER`/`CASHIER` permission gates + audit trail with filtering/sorting, true SQLite-backed P&L/COGS/margin/inventory analytics (no fake verified badge), verified read-only Kirana AI (`VerifiedRuleBasedAiRepository`) with explicit confirmation for actions, and a 5-stage WhatsApp Share/PDF invoice workflow (`DRAFT`, `APPROVED`, `WHATSAPP_OPENED`, `USER_SENT`, `DELIVERY_CONFIRMED`).
- **Trial, Read-Only Mode & Verified ₹299 Payments**: 30-day full trial with Day 23/27/29/30 reminders, single ₹299/year (`29,900` paise, 365-day, zero auto-pay) plan, separated `CUSTOMER_PAYMENTS` vs `OSKHETRI_SUBSCRIPTION` ledgers, read-only expiry protection with full JSON data export, and HMAC-SHA256 webhook + server confirmation payment verification (live gateway calls require configuring `RAZORPAY_*` / `CASHFREE_*` / `PAYU_*` / `PAYMUX_*` credentials in Secrets).

## Documentation
- [Architecture Overview](docs/ARCHITECTURE.md)
- [Database Schema & Migrations](docs/DATABASE.md)
- [Dependency License Register](docs/DEPENDENCY_LICENSES.md)

## Running Tests
```bash
./gradlew :app:testDebugUnitTest --tests "com.example.Part5UpgradeTest" --tests "com.example.OskhetriIntegrationTest" --tests "com.example.Part4OperationsTest" --tests "com.example.Part3OperationsTest" --tests "com.example.KiranaOperationsTest" --tests "com.example.RepositoryIntegrationTest" --tests "com.example.SecurityAndAuthUnitTest" --tests "com.example.ExampleUnitTest"
```
