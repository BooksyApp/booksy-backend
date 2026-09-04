-- #180: commission_rules.category_id was write-only dead weight. CommissionController
-- .createRule set it from the request body, but no resolution path ever read it —
-- CommissionApiImpl.bestRule() targets rules on the `category` VARCHAR plus staff_id
-- and service_id. Drop the redundant column so the targeting model has one obvious
-- shape (staff_id / service_id / category).
ALTER TABLE commission_rules DROP COLUMN IF EXISTS category_id;
