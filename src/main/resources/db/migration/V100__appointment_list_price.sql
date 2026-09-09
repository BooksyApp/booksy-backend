-- An offer could be given but not measured.
--
-- `appointments.price` holds what the client pays, which is already the discounted number,
-- so nothing in the database said what the booking would have cost. Comparing against
-- today's `services.price` is not an answer either: a salon that raises its prices in
-- March would retroactively change what its January sale appears to have cost it.
--
-- The list price is written once, at the moment the booking is priced, alongside the price
-- it is charged at. Null means no offer was running — which is most rows, and cheaper to
-- store than a duplicate of the price on every one of them.

ALTER TABLE appointments ADD COLUMN IF NOT EXISTS list_price NUMERIC(10, 2);

ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointments_list_price;
ALTER TABLE appointments ADD CONSTRAINT chk_appointments_list_price
    CHECK (list_price IS NULL OR list_price >= 0);

-- The analytics page asks "what did our offers cost us this month" for one business at a
-- time, and only the discounted rows matter to it.
CREATE INDEX IF NOT EXISTS idx_appointments_discounted ON appointments (business_id, appointment_date)
    WHERE list_price IS NOT NULL;
