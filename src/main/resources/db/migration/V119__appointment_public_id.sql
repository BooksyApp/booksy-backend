-- Public (opaque) booking identifier exposed over the API instead of the sequential id.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS public_id UUID;
UPDATE appointments SET public_id = gen_random_uuid() WHERE public_id IS NULL;
ALTER TABLE appointments ALTER COLUMN public_id SET NOT NULL;
ALTER TABLE appointments ALTER COLUMN public_id SET DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX IF NOT EXISTS ux_appointments_public_id ON appointments (public_id);
