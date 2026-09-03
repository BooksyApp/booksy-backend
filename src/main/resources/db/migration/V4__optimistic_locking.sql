-- #32: optimistic locking. Every entity updated through a JPA repository gets a
-- @Version column so a concurrent edit fails with OptimisticLockException instead
-- of silently clobbering the other writer.
ALTER TABLE services            ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE addons              ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE categories          ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE quick_sale_items    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE staff               ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE staff_working_hours ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE time_off            ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE business_hours      ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE users               ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
