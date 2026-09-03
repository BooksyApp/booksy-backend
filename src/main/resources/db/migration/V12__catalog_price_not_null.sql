-- #120: a catalog price should always carry a value (0 = free, never "unknown").
-- Backfill existing nulls, then default 0 + NOT NULL on services / addons /
-- quick_sale_items. sale_items.unit_price/total_price and appointments.price are
-- left nullable — those can legitimately be unpriced at insert time.

UPDATE services         SET price = 0 WHERE price IS NULL;
UPDATE addons           SET price = 0 WHERE price IS NULL;
UPDATE quick_sale_items SET price = 0 WHERE price IS NULL;

ALTER TABLE services         ALTER COLUMN price SET DEFAULT 0;
ALTER TABLE services         ALTER COLUMN price SET NOT NULL;
ALTER TABLE addons           ALTER COLUMN price SET DEFAULT 0;
ALTER TABLE addons           ALTER COLUMN price SET NOT NULL;
ALTER TABLE quick_sale_items ALTER COLUMN price SET DEFAULT 0;
ALTER TABLE quick_sale_items ALTER COLUMN price SET NOT NULL;
