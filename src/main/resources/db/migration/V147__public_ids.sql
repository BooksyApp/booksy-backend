-- UUID migration, phase 0 (business/product/uuid-migration-plan-2026-11-16.md §1.4).
-- Every client-exposed table gets an opaque public id, same convention as appointments
-- (V119) and businesses (V143): the BIGINT PK and all FKs stay internal and unchanged;
-- public_id is what will leave the server. Additive only — no API change in this version.
--
-- Per table, copying V119: add nullable column, backfill, default, NOT NULL, unique index.
-- Row counts on staging 2026-11-16 are all < 400 (largest: clients 311, business_hours 133,
-- notification_log 108), so the brief ACCESS EXCLUSIVE lock per table is milliseconds.
-- Adding the column WITHOUT a default first keeps it a catalog-only change; the default is
-- set afterwards, so only the explicit backfill UPDATE touches rows.
--
-- Not included: review_photos (PK = review_id + upload_id, upload_id is already a UUID) and
-- review_requests (keyed by appointment_id) — neither has its own id column. Internal-only
-- tables (§1.4 second list) get nothing.
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY[
        'users', 'clients', 'staff', 'business_roles', 'staff_invites', 'invitations',
        'services', 'categories', 'addons', 'service_packages', 'resource_types', 'products',
        'suppliers', 'purchase_orders', 'purchase_order_lines', 'stock_movements',
        'reviews', 'business_photos', 'client_photos', 'client_notes', 'client_favorites',
        'time_off', 'shifts', 'business_hours', 'business_hours_exceptions', 'recurring_blocks',
        'waitlist_entries', 'time_entries',
        'sales', 'sale_items', 'sale_payments', 'quick_sale_items', 'invoices', 'refunds',
        'expenses', 'cash_drawer_sessions', 'cash_drawer_movements', 'gift_cards',
        'memberships', 'client_memberships', 'client_packages', 'loyalty_cards',
        'client_loyalty_cards', 'promo_codes', 'salon_promotions', 'marketing_campaigns',
        'commission_rules', 'commissions', 'commission_payments', 'payroll_runs', 'payroll_lines',
        'payout_batches', 'payout_items',
        'support_tickets', 'support_messages', 'abuse_cases', 'admin_notes', 'referral_codes',
        'referral_usages', 'platform_referrals', 'customer_payment_methods', 'notification_log'
    ]
    LOOP
        IF to_regclass('public.' || t) IS NULL THEN
            RAISE NOTICE 'public_ids: table % does not exist, skipped', t;
            CONTINUE;
        END IF;
        EXECUTE format('ALTER TABLE %I ADD COLUMN IF NOT EXISTS public_id UUID', t);
        EXECUTE format('UPDATE %I SET public_id = gen_random_uuid() WHERE public_id IS NULL', t);
        EXECUTE format('ALTER TABLE %I ALTER COLUMN public_id SET DEFAULT gen_random_uuid()', t);
        EXECUTE format('ALTER TABLE %I ALTER COLUMN public_id SET NOT NULL', t);
        EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I (public_id)', 'ux_' || t || '_public_id', t);
    END LOOP;
END $$;
