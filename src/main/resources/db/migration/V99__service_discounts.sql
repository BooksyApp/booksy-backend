-- A salon had no way to put anything on offer.
--
-- Promo codes existed, but a code is a thing a customer has to already know: it does
-- nothing for the salon that wants to fill a quiet Tuesday, and nothing on the card that
-- makes somebody stop scrolling. Every marketplace this product competes with leads with
-- a price that has been cut, and booqi could not express one at all.
--
-- On the service rather than the business, because that is where the price lives and
-- because "20% off colour this month" is the offer salons actually run — a whole-salon
-- discount is the same thing applied to every row.

ALTER TABLE services ADD COLUMN IF NOT EXISTS discount_percent  NUMERIC(5, 2);
-- The window. Both NULL means the offer runs until the salon turns it off, which is what
-- a permanent "new client price" is.
ALTER TABLE services ADD COLUMN IF NOT EXISTS discount_starts_on DATE;
ALTER TABLE services ADD COLUMN IF NOT EXISTS discount_ends_on   DATE;
-- What the salon wants the badge to say, when "-20%" is not the point: "New client
-- price", "Student Tuesday". Falls back to the percentage.
ALTER TABLE services ADD COLUMN IF NOT EXISTS discount_label     VARCHAR(40);

ALTER TABLE services DROP CONSTRAINT IF EXISTS chk_services_discount;
ALTER TABLE services ADD CONSTRAINT chk_services_discount
    CHECK (discount_percent IS NULL OR (discount_percent > 0 AND discount_percent <= 90));

ALTER TABLE services DROP CONSTRAINT IF EXISTS chk_services_discount_window;
ALTER TABLE services ADD CONSTRAINT chk_services_discount_window
    CHECK (discount_starts_on IS NULL OR discount_ends_on IS NULL OR discount_starts_on <= discount_ends_on);

-- The customer list asks "does this salon have anything on offer today" for every salon
-- on the screen, so it has to be cheap.
CREATE INDEX IF NOT EXISTS idx_services_discount ON services (business_id)
    WHERE discount_percent IS NOT NULL;
