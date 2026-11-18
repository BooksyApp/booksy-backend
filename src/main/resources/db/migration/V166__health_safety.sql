-- FG-W3-08: health and safety practices shown on the salon profile. health_safety holds
-- comma-separated codes from business.HealthSafety (an allowlist); the note is free text.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS health_safety VARCHAR(255);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS health_safety_note TEXT;
