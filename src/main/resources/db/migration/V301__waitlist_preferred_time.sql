-- The exact time the customer tried to book when they joined the waitlist (the slot that was
-- full), so the salon sees the waiting client at that time in the master's column.
ALTER TABLE waitlist_entries ADD COLUMN IF NOT EXISTS preferred_time TIME;
