# OSKHETRI Database Schema & Migrations (v6)

## Engine & Strategy
- **Client Offline Store**: Room SQLite (`oskhetri_kirana_os.db`, schema version `6`) with foreign-key constraints, tenant-scoped indexes, and explicit schema migrations (`MIGRATION_1_2` through `MIGRATION_5_6`).
- **Server Reference DDL**: Normalized SQL migrations under `database/migrations/` (`0001_initial_schema.sql`, `0002_upi_and_whatsapp_opt_in.sql`, `0003_part2_operations.sql`, `0004_part3_growth_comms_cash_ai.sql`, `0005_part4_networks_multistore_i18n_sub_pay.sql`, `0006_part5_complete_upgrade.sql`).
- **Primary Keys**: UUID v4 strings (`IdGenerator.newUuid()`) generated offline-safe on creation.

## `v5 -> v6` Migration (`MIGRATION_5_6`)
- Wipes legacy plaintext `email_verification_token` and `password_reset_token` fields in `users` (`NULL` + legacy expiry cleared).
- Alters `shops` with `alt_upi_id`, `alt_upi_label`, `branch_status` (`ACTIVE` / `PENDING_APPROVAL` / `REJECTED`), `approved_by_user_id`, `approved_at`.
- Alters `products` and `product_variants` with Legal Metrology & regulatory compliance fields (`is_packaged_retail`, `allow_loose_sale`, `loose_sale_forbidden_by_law`, `regulated_category`, `requires_age_verification`, `min_legal_age_years`, `gst_bps`, `hsn_code`).
- Alters `sale_bills` with split-tender totals (`cash_paid_paise`, `upi_paid_paise`, `khata_charged_paise`, `paid_total_paise`, `outstanding_paise`, `merchant_upi_vpa`, `upi_tx_reference`, `upi_verification_status`).
- Alters `whatsapp_message_logs` with `reviewed_by_user_id`, `reviewed_at`, `user_sent_at`, `confirmed_at`, and migrates legacy statuses (`DRAFTED` -> `DRAFT`, `HANDED_OFF_UNVERIFIED` -> `WHATSAPP_OPENED`).
- Creates 8 new normalized Part 5 tables (`otp_tokens`, `otp_rate_limits`, `unit_conversions`, `bulk_receiving_records`, `bulk_receiving_items`, `price_history`, `sale_payment_records`, `payment_ledger_entries`) and backfills `sale_payment_records` for historical bills.

## Normalized Tables (48 Entities)
### Part 1 Core Auth, Tenant & Ledger Tables (13)
1. `users`: Owner/staff identity, PBKDF2 hash & salt, verification status (`email_verification_token` wiped null in v6), TOTP 2FA, plus Part 4 `preferred_language`.
2. `sessions`: Device sessions storing SHA-256 `token_hash`, `active_shop_id`, revocation state, and expiry.
3. `shops`: Tenant stores (`shop_code`, `name`, `city`, `state`, `gstin`, `upi_id`, `alt_upi_id`, `alt_upi_label`, `branch_status`, `network_discoverable`, `sync_status`).
4. `roles`: Normalized RBAC roles (`OWNER`, `MANAGER`, `CASHIER`).
5. `permissions`: Granular RBAC keys (`shop:manage`, `staff:manage`, `billing:create`, `khata:write`, `inventory:write`, `purchases:write`, `expenses:write`, `analytics:read`, `audit:read`, `subscription:manage`, `backup:export`).
6. `role_permissions`: Many-to-many join mapping roles to permissions.
7. `shop_memberships`: Unique `(shop_id, user_id)` binding users to stores.
8. `products`: Tenant-isolated SKUs with purchase cost, MRP ceiling, selling price, GST, HSN, Legal Metrology packaged/loose flags, regulated category, and age verification metadata.
9. `customers`: Tenant-isolated Khata accounts with opening/closing balances, credit limits, due dates, WhatsApp opt-in, receipt language, and loyalty points.
10. `transactions`: Financial ledger (`SALE`, `SALE_RETURN`, `KHATA_CREDIT`, `KHATA_PAYMENT`, `PURCHASE`, `PURCHASE_RETURN`, `SUPPLIER_PAYMENT`, `EXPENSE`) with `(shop_id, idempotency_key)` deduplication.
11. `audit_events`: Append-only operational and security audit trail.
12. `subscription_records`: Per-store plan (`TRIAL_30D` / `ANNUAL_299`), billing cycle, `amount_paise`, trial window, Day 23/27/29/30 reminder tracking, `auto_renew` (`false`), and read-only expiry timestamp.
13. `sync_queue`: Offline mutation outbox with idempotency, local/remote versions, conflict JSON, and status.

### Part 2 Operations Tables (14)
14. `product_variants`
15. `stock_batches`
16. `stock_movements`
17. `stock_transfers`
18. `held_bills`
19. `sale_bills`
20. `sale_bill_items`
21. `khata_ledger_entries`
22. `suppliers`
23. `purchase_orders`
24. `purchase_order_items`
25. `purchase_invoices`
26. `purchase_invoice_items`
27. `supplier_payments`

### Part 3 Growth, Communications & Cash Drawer Tables (5)
28. `whatsapp_templates`
29. `whatsapp_message_logs`
30. `customer_reward_offers`
31. `cash_drawer_sessions`
32. `cash_ledger_entries`

### Part 4 Networks, Governance & Payments Tables (8)
33. `shared_barcode_catalog`
34. `network_merchant_profiles`
35. `network_stock_exchanges`
36. `network_messages`
37. `group_purchase_pools`
38. `group_purchase_pledges`
39. `approval_requests`
40. `subscription_payments`

### Part 5 Security, Conversions, Bulk Receiving, Smart Pricing & Split Ledger Tables (8)
41. `otp_tokens`: Salted SHA-256 OTP hashes scoped by `purpose`, `expires_at_epoch_ms`, `consumed_at_epoch_ms`, `invalidated_at_epoch_ms`, `failed_attempts`, and `max_attempts`.
42. `otp_rate_limits`: Per-email and per-client/IP rate-limit buckets and resend cooldown timestamps.
43. `unit_conversions`: Store-scoped product conversions (`pack_unit_name`, `base_unit_name`, `base_units_per_pack_milli`, quick-sale flags, and sellability).
44. `bulk_receiving_records`: Godown-to-store receiving headers (`receipt_number`, `supplier_id`, `received_by_user_id`, `total_cost_paise`, `correction_of_receipt_id`, `(shop_id, idempotency_key)`).
45. `bulk_receiving_items`: Line items linking pack quantity (`pack_qty_milli`), multiplier (`multiplier_milli`), and computed `base_units_added_milli` per product.
46. `price_history`: Immutable log of purchase cost, MRP, selling price, GST, change reason, and authorizing actor (`changed_by_user_id`, `changed_by_role`).
47. `sale_payment_records`: Normalized split-tender records (`CASH`, `UPI`, `KHATA`) storing selected `merchant_vpa`, `tx_reference`, `verification_status` (`CONFIRMED`, `PENDING_RECONCILIATION`, `RECONCILED`, `REFUNDED`), and refund amounts.
48. `payment_ledger_entries`: Separated merchant bookkeeping enforcing distinct `ledger_book` partitions (`CUSTOMER_PAYMENTS` vs `OSKHETRI_SUBSCRIPTION`).
