-- Assisted onboarding from just an email: the salon may carry a placeholder name ("Salon Leyla") until its owner
-- sets the real one. needs_name stays true while the business name is still the placeholder.
ALTER TABLE assisted_salons ADD COLUMN IF NOT EXISTS needs_name BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE assisted_salons ADD COLUMN IF NOT EXISTS placeholder_name VARCHAR(255);
