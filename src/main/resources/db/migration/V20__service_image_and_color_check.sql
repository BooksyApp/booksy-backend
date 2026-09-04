-- #179: services get an optional image, and `color` is constrained to #RRGGBB.
-- Historically `color` was a free-form string; the CHECKs are NOT VALID so existing
-- rows are left alone and only new/updated rows must be a 6-digit hex value.

ALTER TABLE services ADD COLUMN IF NOT EXISTS image_url VARCHAR(2048);

ALTER TABLE services ADD CONSTRAINT chk_services_color_hex
    CHECK (color IS NULL OR color ~ '^#[0-9A-Fa-f]{6}$') NOT VALID;
ALTER TABLE addons ADD CONSTRAINT chk_addons_color_hex
    CHECK (color IS NULL OR color ~ '^#[0-9A-Fa-f]{6}$') NOT VALID;
ALTER TABLE quick_sale_items ADD CONSTRAINT chk_quick_sale_items_color_hex
    CHECK (color IS NULL OR color ~ '^#[0-9A-Fa-f]{6}$') NOT VALID;
