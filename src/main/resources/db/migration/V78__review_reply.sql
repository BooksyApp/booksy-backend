-- salon-hub: the reviews page had a Reply button that did nothing, and there was nowhere
-- for a reply to live. A salon answering a complaint in public is how a bad review stops
-- being the last word on it — and every competitor in this space has it.
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS reply      TEXT;
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS replied_at TIMESTAMP;
