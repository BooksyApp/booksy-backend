-- One email and one phone number per user account, platform-wide.
-- Mirrors IdentityNormalizer (Java): email = trim + lower, phone = "+" + digits with Azerbaijan as default country.
-- Deploy-safe: duplicates are resolved (oldest account keeps the value) and logged instead of failing the migration.

CREATE TABLE IF NOT EXISTS identity_dedupe_log (
    id        BIGSERIAL PRIMARY KEY,
    user_id   BIGINT       NOT NULL,
    field     VARCHAR(20)  NOT NULL,
    old_value VARCHAR(320),
    at        TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE OR REPLACE FUNCTION identity_norm_phone(p TEXT) RETURNS TEXT AS $$
DECLARE
    t TEXT := btrim(coalesce(p, ''));
    d TEXT := regexp_replace(btrim(coalesce(p, '')), '[^0-9]', '', 'g');
BEGIN
    IF d = '' THEN RETURN NULL; END IF;
    IF left(t, 1) = '+' THEN RETURN '+' || d; END IF;
    IF left(d, 2) = '00' THEN RETURN '+' || substr(d, 3); END IF;
    IF left(d, 3) = '994' AND length(d) = 12 THEN RETURN '+' || d; END IF;
    IF left(d, 1) = '0' AND length(d) = 10 THEN RETURN '+994' || substr(d, 2); END IF;
    IF length(d) = 9 THEN RETURN '+994' || d; END IF;
    RETURN '+' || d;
END;
$$ LANGUAGE plpgsql IMMUTABLE;

-- (a1) Emails that collide once trimmed and lower-cased: the lowest id keeps the address, the others get
-- a plus-tag (local+dupN@domain) so the unique index can be built; every change is logged.
WITH ranked AS (
    SELECT id, email, row_number() OVER (PARTITION BY lower(btrim(email)) ORDER BY id) AS rn
    FROM users
), dupes AS (
    SELECT id, email FROM ranked WHERE rn > 1
), logged AS (
    INSERT INTO identity_dedupe_log (user_id, field, old_value)
    SELECT id, 'email', email FROM dupes RETURNING user_id
)
UPDATE users u
SET email = split_part(lower(btrim(u.email)), '@', 1) || '+dup' || u.id || '@'
            || substr(lower(btrim(u.email)), position('@' in lower(btrim(u.email))) + 1)
WHERE u.id IN (SELECT user_id FROM logged)
  AND position('@' in u.email) > 0;

-- (b1) Normalize every email.
UPDATE users SET email = lower(btrim(email)) WHERE email <> lower(btrim(email));

-- (a2) Phones that collide once normalized: the lowest id keeps it, the others lose it (logged).
WITH ranked AS (
    SELECT id, phone, row_number() OVER (PARTITION BY identity_norm_phone(phone) ORDER BY id) AS rn
    FROM users
    WHERE identity_norm_phone(phone) IS NOT NULL
), dupes AS (
    SELECT id, phone FROM ranked WHERE rn > 1
), logged AS (
    INSERT INTO identity_dedupe_log (user_id, field, old_value)
    SELECT id, 'phone', phone FROM dupes RETURNING user_id
)
UPDATE users SET phone = NULL WHERE id IN (SELECT user_id FROM logged);

-- (b2) Normalize every remaining phone; blank or digitless values become NULL.
UPDATE users SET phone = identity_norm_phone(phone) WHERE phone IS NOT NULL;

DROP FUNCTION identity_norm_phone(TEXT);

-- (c) The guarantee itself.
CREATE UNIQUE INDEX uq_users_email_lower ON users (lower(email));
CREATE UNIQUE INDEX uq_users_phone ON users (phone) WHERE phone IS NOT NULL AND phone <> '';
