-- The hub offers "Minimum" (FROM) and "Range" (RANGE) price types, but V15 only
-- allowed FIXED/PERCENTAGE, so saving such a service failed with 409. Widen the checks.
ALTER TABLE services DROP CONSTRAINT IF EXISTS chk_services_price_type;
ALTER TABLE services ADD CONSTRAINT chk_services_price_type
    CHECK (price_type IS NULL OR price_type IN ('FIXED', 'PERCENTAGE', 'FROM', 'RANGE')) NOT VALID;
ALTER TABLE addons DROP CONSTRAINT IF EXISTS chk_addons_price_type;
ALTER TABLE addons ADD CONSTRAINT chk_addons_price_type
    CHECK (price_type IS NULL OR price_type IN ('FIXED', 'PERCENTAGE', 'FROM', 'RANGE')) NOT VALID;
ALTER TABLE quick_sale_items DROP CONSTRAINT IF EXISTS chk_quick_sale_items_price_type;
ALTER TABLE quick_sale_items ADD CONSTRAINT chk_quick_sale_items_price_type
    CHECK (price_type IS NULL OR price_type IN ('FIXED', 'PERCENTAGE', 'FROM', 'RANGE')) NOT VALID;
