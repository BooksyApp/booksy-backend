-- Track B (2026-11-20): memberships and prepaid packages go live (hub builder, till sale and
-- redemption, public salon page). Packages get an optional description and a validity window.
UPDATE feature_flags SET enabled = true, updated_at = now()
 WHERE scope_type = 'global' AND flag_key IN ('memberships', 'packages');

ALTER TABLE service_packages ADD COLUMN IF NOT EXISTS description VARCHAR(500);
ALTER TABLE service_packages ADD COLUMN IF NOT EXISTS valid_days  INTEGER;
