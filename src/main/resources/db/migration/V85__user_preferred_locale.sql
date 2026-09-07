-- The app could offer a language picker but had nowhere to put the answer, so every
-- customer received email in whatever locale the booking request happened to carry.
ALTER TABLE users ADD COLUMN IF NOT EXISTS preferred_locale VARCHAR(8);
