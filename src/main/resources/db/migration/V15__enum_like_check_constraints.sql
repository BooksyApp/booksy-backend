-- #94: enum-like String columns had no @Enumerated and no guard. Constrain the ones
-- whose value set is fully defined by the code. Added NOT VALID so a pre-existing
-- rogue row can't block the deploy — every new write is checked, and a bad value now
-- surfaces as a 409 (DataIntegrityViolationException) instead of being stored silently.

ALTER TABLE users ADD CONSTRAINT chk_users_role
    CHECK (role IN ('CUSTOMER', 'BUSINESS_OWNER', 'ADMIN')) NOT VALID;

ALTER TABLE services ADD CONSTRAINT chk_services_price_type
    CHECK (price_type IS NULL OR price_type IN ('FIXED', 'PERCENTAGE')) NOT VALID;
ALTER TABLE addons ADD CONSTRAINT chk_addons_price_type
    CHECK (price_type IS NULL OR price_type IN ('FIXED', 'PERCENTAGE')) NOT VALID;
ALTER TABLE quick_sale_items ADD CONSTRAINT chk_quick_sale_items_price_type
    CHECK (price_type IS NULL OR price_type IN ('FIXED', 'PERCENTAGE')) NOT VALID;

ALTER TABLE business_hours ADD CONSTRAINT chk_business_hours_day_of_week
    CHECK (day_of_week IN ('MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY','SATURDAY','SUNDAY')) NOT VALID;
ALTER TABLE staff_working_hours ADD CONSTRAINT chk_staff_working_hours_day_of_week
    CHECK (day_of_week IN ('MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY','SATURDAY','SUNDAY')) NOT VALID;

-- services.service_type is intentionally NOT constrained here: the code writes both
-- 'standard' (catalog) and 'SERVICE' (sales/quick-sale) into service_type columns, so
-- there is no single well-defined value set yet.
