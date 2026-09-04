-- #293: role tier per staff member (OWNER / MANAGER / STAFF). Default STAFF for
-- every existing row — no behaviour change, since only the business owner (matched
-- via businesses.owner_id) currently authenticates. Finer enforcement waits on
-- staff login (out of scope here); this is the data model + the assign endpoint.

ALTER TABLE staff ADD COLUMN IF NOT EXISTS role VARCHAR(20) NOT NULL DEFAULT 'STAFF';

ALTER TABLE staff ADD CONSTRAINT chk_staff_role CHECK (role IN ('OWNER', 'MANAGER', 'STAFF'));
