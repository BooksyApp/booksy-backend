-- Waitlist v2: a date range and time-of-day preferences, the slot currently on offer, and
-- "added by the salon". Existing rows keep working (all new columns are optional).
ALTER TABLE waitlist_entries ADD COLUMN IF NOT EXISTS preferred_end_date DATE;
ALTER TABLE waitlist_entries ADD COLUMN IF NOT EXISTS time_of_day VARCHAR(40);
ALTER TABLE waitlist_entries ADD COLUMN IF NOT EXISTS freed_date DATE;
ALTER TABLE waitlist_entries ADD COLUMN IF NOT EXISTS last_offer_key VARCHAR(80);
ALTER TABLE waitlist_entries ADD COLUMN IF NOT EXISTS added_by_salon BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX IF NOT EXISTS idx_waitlist_open ON waitlist_entries (business_id, status, preferred_date);
