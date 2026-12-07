-- OSKHETRI Migration 0006: Part 5 Complete Upgrade (V3)
-- Safe, non-destructive schema migration v5 -> v6 preserving all Parts 1-4 user data.

UPDATE users SET email_verification_token = NULL, reset_token = NULL, reset_token_expires_at = NULL;

ALTER TABLE shops ADD COLUMN alt_upi_id TEXT NOT NULL DEFAULT '';
ALTER TABLE shops ADD COLUMN upi_merchant_name TEXT NOT NULL DEFAULT '';
ALTER TABLE shops ADD COLUMN upi_setup_notes TEXT NOT NULL DEFAULT '';
ALTER TABLE shops ADD COLUMN branch_status TEXT NOT NULL DEFAULT 'APPROVED';
ALTER TABLE shops ADD COLUMN is_primary_branch INTEGER NOT NULL DEFAULT 1;

ALTER TABLE products ADD COLUMN is_packaged_good INTEGER NOT NULL DEFAULT 1;
ALTER TABLE products ADD COLUMN allow_loose_sale INTEGER NOT NULL DEFAULT 0;
ALTER TABLE products ADD COLUMN legal_regulation_type TEXT NOT NULL DEFAULT 'NONE';
ALTER TABLE products ADD COLUMN is_age_restricted INTEGER NOT NULL DEFAULT 0;
ALTER TABLE products ADD COLUMN min_age_years INTEGER NOT NULL DEFAULT 0;
ALTER TABLE products ADD COLUMN pack_sealed_no_repack INTEGER NOT NULL DEFAULT 0;

ALTER TABLE product_variants ADD COLUMN allow_loose_sale INTEGER NOT NULL DEFAULT 0;
ALTER TABLE product_variants ADD COLUMN pack_sealed_no_repack INTEGER NOT NULL DEFAULT 0;
ALTER TABLE product_variants ADD COLUMN base_unit_multiplier_milli INTEGER NOT NULL DEFAULT 1000;

ALTER TABLE sale_bills ADD COLUMN payment_status TEXT NOT NULL DEFAULT 'PAYMENT_CONFIRMED';
ALTER TABLE sale_bills ADD COLUMN paid_cash_paise INTEGER NOT NULL DEFAULT 0;
ALTER TABLE sale_bills ADD COLUMN paid_upi_paise INTEGER NOT NULL DEFAULT 0;
ALTER TABLE sale_bills ADD COLUMN paid_other_paise INTEGER NOT NULL DEFAULT 0;
ALTER TABLE sale_bills ADD COLUMN outstanding_paise INTEGER NOT NULL DEFAULT 0;

UPDATE sale_bills SET paid_cash_paise = paid_amount_paise WHERE payment_mode = 'CASH';
UPDATE sale_bills SET paid_upi_paise = paid_amount_paise WHERE payment_mode = 'UPI';

UPDATE whatsapp_message_logs SET delivery_status = 'DRAFT' WHERE delivery_status = 'DRAFTED';
UPDATE whatsapp_message_logs SET delivery_status = 'WHATSAPP_OPENED' WHERE delivery_status = 'HANDED_OFF_UNVERIFIED';
UPDATE whatsapp_message_logs SET delivery_status = 'DELIVERY_CONFIRMED' WHERE delivery_status = 'PROVIDER_CONFIRMED';

CREATE TABLE IF NOT EXISTS otp_tokens (
  id TEXT NOT NULL PRIMARY KEY,
  email TEXT NOT NULL,
  user_id TEXT,
  purpose TEXT NOT NULL,
  otp_hash TEXT NOT NULL,
  salt_hex TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  max_attempts INTEGER NOT NULL DEFAULT 5,
  is_used INTEGER NOT NULL DEFAULT 0,
  is_invalidated INTEGER NOT NULL DEFAULT 0,
  expires_at INTEGER NOT NULL,
  created_at INTEGER NOT NULL,
  used_at INTEGER,
  delivery_status TEXT NOT NULL DEFAULT 'PENDING',
  request_ip_or_device TEXT NOT NULL DEFAULT 'local-device'
);
CREATE INDEX IF NOT EXISTS index_otp_tokens_email ON otp_tokens(email);
CREATE INDEX IF NOT EXISTS index_otp_tokens_purpose ON otp_tokens(purpose);
CREATE INDEX IF NOT EXISTS index_otp_tokens_created_at ON otp_tokens(created_at);

CREATE TABLE IF NOT EXISTS otp_rate_limits (
  bucket_key TEXT NOT NULL PRIMARY KEY,
  window_start_at INTEGER NOT NULL,
  request_count INTEGER NOT NULL,
  last_sent_at INTEGER NOT NULL,
  locked_until INTEGER
);

CREATE TABLE IF NOT EXISTS unit_conversions (
  id TEXT NOT NULL PRIMARY KEY,
  shop_id TEXT NOT NULL,
  product_id TEXT NOT NULL,
  from_unit TEXT NOT NULL,
  to_base_unit TEXT NOT NULL,
  base_units_per_pack_milli INTEGER NOT NULL,
  barcode TEXT NOT NULL DEFAULT '',
  pack_selling_price_paise INTEGER,
  pack_purchase_cost_paise INTEGER,
  is_default_receive_unit INTEGER NOT NULL DEFAULT 0,
  is_quick_sale_unit INTEGER NOT NULL DEFAULT 0,
  is_active INTEGER NOT NULL DEFAULT 1,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  FOREIGN KEY(product_id) REFERENCES products(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_unit_conversions_shop_id ON unit_conversions(shop_id);
CREATE INDEX IF NOT EXISTS index_unit_conversions_product_id ON unit_conversions(product_id);
CREATE UNIQUE INDEX IF NOT EXISTS index_unit_conversions_shop_id_product_id_from_unit ON unit_conversions(shop_id, product_id, from_unit);
CREATE INDEX IF NOT EXISTS index_unit_conversions_barcode ON unit_conversions(barcode);

CREATE TABLE IF NOT EXISTS bulk_receiving_records (
  id TEXT NOT NULL PRIMARY KEY,
  shop_id TEXT NOT NULL,
  receipt_number TEXT NOT NULL,
  idempotency_key TEXT NOT NULL,
  supplier_id TEXT,
  supplier_name TEXT NOT NULL,
  source_location TEXT NOT NULL DEFAULT 'Godown',
  received_date_millis INTEGER NOT NULL,
  total_cost_paise INTEGER NOT NULL,
  total_packs_count INTEGER NOT NULL,
  total_base_units_milli INTEGER NOT NULL,
  status TEXT NOT NULL DEFAULT 'COMPLETED',
  reversed_by_id TEXT,
  notes TEXT NOT NULL DEFAULT '',
  actor_user_id TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS index_bulk_receiving_records_shop_id ON bulk_receiving_records(shop_id);
CREATE UNIQUE INDEX IF NOT EXISTS index_bulk_receiving_records_receipt_number ON bulk_receiving_records(receipt_number);
CREATE UNIQUE INDEX IF NOT EXISTS index_bulk_receiving_records_shop_id_idempotency_key ON bulk_receiving_records(shop_id, idempotency_key);
CREATE INDEX IF NOT EXISTS index_bulk_receiving_records_created_at ON bulk_receiving_records(created_at);

CREATE TABLE IF NOT EXISTS bulk_receiving_items (
  id TEXT NOT NULL PRIMARY KEY,
  shop_id TEXT NOT NULL,
  receiving_id TEXT NOT NULL,
  product_id TEXT NOT NULL,
  product_name TEXT NOT NULL,
  variant_id TEXT,
  barcode_scanned TEXT NOT NULL DEFAULT '',
  pack_unit_name TEXT NOT NULL,
  pack_qty_milli INTEGER NOT NULL,
  base_units_per_pack_milli INTEGER NOT NULL,
  total_base_units_milli INTEGER NOT NULL,
  pack_cost_paise INTEGER NOT NULL,
  base_unit_cost_paise INTEGER NOT NULL,
  line_cost_paise INTEGER NOT NULL,
  batch_number TEXT NOT NULL DEFAULT '',
  expiry_date_millis INTEGER,
  FOREIGN KEY(receiving_id) REFERENCES bulk_receiving_records(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_bulk_receiving_items_shop_id ON bulk_receiving_items(shop_id);
CREATE INDEX IF NOT EXISTS index_bulk_receiving_items_receiving_id ON bulk_receiving_items(receiving_id);
CREATE INDEX IF NOT EXISTS index_bulk_receiving_items_product_id ON bulk_receiving_items(product_id);

CREATE TABLE IF NOT EXISTS price_history (
  id TEXT NOT NULL PRIMARY KEY,
  shop_id TEXT NOT NULL,
  product_id TEXT NOT NULL,
  variant_id TEXT,
  product_name TEXT NOT NULL,
  old_purchase_cost_paise INTEGER NOT NULL,
  new_purchase_cost_paise INTEGER NOT NULL,
  old_mrp_paise INTEGER NOT NULL,
  new_mrp_paise INTEGER NOT NULL,
  old_selling_price_paise INTEGER NOT NULL,
  new_selling_price_paise INTEGER NOT NULL,
  old_gst_bps INTEGER NOT NULL,
  new_gst_bps INTEGER NOT NULL,
  margin_bps INTEGER NOT NULL,
  reason TEXT NOT NULL,
  actor_user_id TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS index_price_history_shop_id ON price_history(shop_id);
CREATE INDEX IF NOT EXISTS index_price_history_product_id ON price_history(product_id);
CREATE INDEX IF NOT EXISTS index_price_history_created_at ON price_history(created_at);

CREATE TABLE IF NOT EXISTS sale_payment_records (
  id TEXT NOT NULL PRIMARY KEY,
  shop_id TEXT NOT NULL,
  bill_id TEXT NOT NULL,
  bill_number TEXT NOT NULL,
  tender_type TEXT NOT NULL,
  amount_paise INTEGER NOT NULL,
  refunded_paise INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL DEFAULT 'PAYMENT_UNVERIFIED',
  upi_vpa_used TEXT NOT NULL DEFAULT '',
  upi_tr_ref TEXT NOT NULL DEFAULT '',
  provider_name TEXT NOT NULL DEFAULT '',
  provider_payment_id TEXT,
  webhook_verified INTEGER NOT NULL DEFAULT 0,
  reconciled INTEGER NOT NULL DEFAULT 0,
  idempotency_key TEXT NOT NULL,
  notes TEXT NOT NULL DEFAULT '',
  actor_user_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  FOREIGN KEY(bill_id) REFERENCES sale_bills(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS index_sale_payment_records_shop_id ON sale_payment_records(shop_id);
CREATE INDEX IF NOT EXISTS index_sale_payment_records_bill_id ON sale_payment_records(bill_id);
CREATE UNIQUE INDEX IF NOT EXISTS index_sale_payment_records_shop_id_idempotency_key ON sale_payment_records(shop_id, idempotency_key);
CREATE INDEX IF NOT EXISTS index_sale_payment_records_upi_tr_ref ON sale_payment_records(upi_tr_ref);

CREATE TABLE IF NOT EXISTS payment_ledger_entries (
  id TEXT NOT NULL PRIMARY KEY,
  shop_id TEXT NOT NULL,
  ledger_book TEXT NOT NULL,
  entry_kind TEXT NOT NULL,
  reference_id TEXT NOT NULL,
  reference_number TEXT NOT NULL,
  payment_record_id TEXT,
  tender_type TEXT NOT NULL,
  amount_paise INTEGER NOT NULL,
  status TEXT NOT NULL,
  vpa_or_account TEXT NOT NULL DEFAULT '',
  idempotency_key TEXT NOT NULL,
  notes TEXT NOT NULL DEFAULT '',
  actor_user_id TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS index_payment_ledger_entries_shop_id ON payment_ledger_entries(shop_id);
CREATE INDEX IF NOT EXISTS index_payment_ledger_entries_ledger_book ON payment_ledger_entries(ledger_book);
CREATE INDEX IF NOT EXISTS index_payment_ledger_entries_reference_id ON payment_ledger_entries(reference_id);
CREATE UNIQUE INDEX IF NOT EXISTS index_payment_ledger_entries_shop_id_idempotency_key ON payment_ledger_entries(shop_id, idempotency_key);
CREATE INDEX IF NOT EXISTS index_payment_ledger_entries_created_at ON payment_ledger_entries(created_at);
