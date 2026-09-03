-- #181: categories had no updatedAt audit column (services/addons/etc. all do).
-- #182: category delete was a hard DELETE while services and addons soft-delete
--       via is_active — a deleted category could not be audited or restored, and
--       cascade behaviour differed from the rest of the catalog.

ALTER TABLE categories ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP DEFAULT NOW();
ALTER TABLE categories ADD COLUMN IF NOT EXISTS is_active  BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX IF NOT EXISTS idx_categories_business_active
    ON categories (business_id, is_active);
