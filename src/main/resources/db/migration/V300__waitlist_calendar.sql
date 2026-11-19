-- Waitlist on the calendar: a waiting client now has an optional time window, the salon can
-- switch automatic "a slot opened" messages off per client, and a freed matching slot is
-- remembered on the entry so the calendar can highlight it ("Yer açıldı").
ALTER TABLE waitlist_entries
    ADD COLUMN IF NOT EXISTS preferred_start_time TIME,
    ADD COLUMN IF NOT EXISTS preferred_end_time   TIME,
    ADD COLUMN IF NOT EXISTS auto_notify          BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS slot_freed_at        TIMESTAMP,
    ADD COLUMN IF NOT EXISTS freed_staff_id       BIGINT,
    ADD COLUMN IF NOT EXISTS freed_start_time     TIME,
    ADD COLUMN IF NOT EXISTS hold_until           TIMESTAMP,
    ADD COLUMN IF NOT EXISTS offer_slots          TEXT,
    ADD COLUMN IF NOT EXISTS offered_at           TIMESTAMP;
