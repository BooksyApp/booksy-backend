-- V143: V142 was taken twice in parallel (booking_source, fb7be3e); this one moved (lead decision).
-- business.getbooqi.tech: the salon panel's URLs are /<name-slug>_<public_id>/..., never the
-- sequential id. Same convention as appointments.public_id (V119) and the app-wide UUID plan:
-- the bigint PK stays internal, public_id is what leaves the server. Existing rows backfilled.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS public_id UUID;
UPDATE businesses SET public_id = gen_random_uuid() WHERE public_id IS NULL;
ALTER TABLE businesses ALTER COLUMN public_id SET DEFAULT gen_random_uuid();
ALTER TABLE businesses ALTER COLUMN public_id SET NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_businesses_public_id ON businesses (public_id);
