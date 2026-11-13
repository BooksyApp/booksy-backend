-- Each salon gets a random, unique 6-digit code. Public URLs are "<name-slug>_<code>"
-- (e.g. /salon/krakow-cuts_482913) instead of the sequential database id, which read as
-- a counter and let anyone walk the salon list by number. The name part is cosmetic: the
-- code alone identifies the salon, so renaming a salon never breaks an old link.

ALTER TABLE businesses ADD COLUMN IF NOT EXISTS public_code VARCHAR(6);

CREATE OR REPLACE FUNCTION new_business_public_code() RETURNS VARCHAR AS $$
DECLARE
    candidate VARCHAR(6);
BEGIN
    LOOP
        candidate := (100000 + floor(random() * 900000))::int::text;
        EXIT WHEN NOT EXISTS (SELECT 1 FROM businesses WHERE public_code = candidate);
    END LOOP;
    RETURN candidate;
END;
$$ LANGUAGE plpgsql;

UPDATE businesses SET public_code = new_business_public_code() WHERE public_code IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS ux_businesses_public_code ON businesses (public_code);
ALTER TABLE businesses ALTER COLUMN public_code SET NOT NULL;

CREATE OR REPLACE FUNCTION set_business_public_code() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.public_code IS NULL THEN
        NEW.public_code := new_business_public_code();
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS businesses_public_code ON businesses;
CREATE TRIGGER businesses_public_code BEFORE INSERT ON businesses
    FOR EACH ROW EXECUTE FUNCTION set_business_public_code();
