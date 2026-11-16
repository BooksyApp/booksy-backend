-- UUID migration (lead decision 2026-11-17): the four admin-managed tables left out of V147
-- also get an opaque public_id — "UUID everywhere", no allow-list exception in the leak guard.
-- business_categories keeps its slug (public URLs use the slug, not the id). supported_countries
-- is keyed by its ISO code and has no numeric id; it gets the column for uniformity.
-- Staging row counts 2026-11-17: business_categories 15, feature_flags 11, blocklist 0,
-- supported_countries 5 — the ACCESS EXCLUSIVE lock per table is milliseconds.
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['business_categories', 'feature_flags', 'blocklist', 'supported_countries']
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
