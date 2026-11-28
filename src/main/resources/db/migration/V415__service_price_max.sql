-- M-02: the upper end of a RANGE price (price = the lower end). Null for every other price type.
ALTER TABLE services ADD COLUMN IF NOT EXISTS price_max NUMERIC(10, 2);
