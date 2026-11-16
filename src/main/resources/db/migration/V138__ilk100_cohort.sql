-- LR-17 / PO-4: the "İlk 100" founding-salon cohort, kept on the salon instead of in a
-- spreadsheet. status: applied / accepted / live / waitlist / declined; seat 1..100 is
-- unique while set; live_at is the day the salon went live in the programme.
ALTER TABLE businesses
    ADD COLUMN IF NOT EXISTS ilk100_status VARCHAR(16),
    ADD COLUMN IF NOT EXISTS ilk100_seat INTEGER,
    ADD COLUMN IF NOT EXISTS ilk100_live_at DATE;

ALTER TABLE businesses
    ADD CONSTRAINT businesses_ilk100_status_chk
        CHECK (ilk100_status IS NULL OR ilk100_status IN ('applied', 'accepted', 'live', 'waitlist', 'declined')),
    ADD CONSTRAINT businesses_ilk100_seat_chk CHECK (ilk100_seat IS NULL OR ilk100_seat BETWEEN 1 AND 100);

CREATE UNIQUE INDEX IF NOT EXISTS ux_businesses_ilk100_seat ON businesses (ilk100_seat) WHERE ilk100_seat IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_businesses_ilk100_status ON businesses (ilk100_status) WHERE ilk100_status IS NOT NULL;
