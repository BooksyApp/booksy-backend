-- A salon owner's own staff profile is hidden by default; any member can be hidden from the
-- calendar columns, the public salon page and online booking while keeping their history.
-- Existing rows stay visible.
ALTER TABLE staff ADD COLUMN IF NOT EXISTS visible BOOLEAN NOT NULL DEFAULT TRUE;
