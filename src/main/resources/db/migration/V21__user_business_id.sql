-- #113: the tenant model had no businessId on the user, so the login response and
-- the JWT carried businessId=0 and every tenant-scoped request re-derived ownership
-- from `businesses.owner_id`. Store the user's primary business on the user row.
ALTER TABLE users ADD COLUMN IF NOT EXISTS business_id BIGINT;

-- Backfill: the lowest-id business the user owns (an owner may have several; this is
-- their "primary" one — the filter still verifies ownership for any other).
UPDATE users u
   SET business_id = (SELECT b.id FROM businesses b WHERE b.owner_id = u.id ORDER BY b.id LIMIT 1)
 WHERE business_id IS NULL;

ALTER TABLE users ADD CONSTRAINT fk_users_business
    FOREIGN KEY (business_id) REFERENCES businesses (id) ON DELETE SET NULL NOT VALID;
