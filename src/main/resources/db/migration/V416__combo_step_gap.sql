-- Combo / package "time between services" (salon-hub AddComboServicePage timeBetweenMinutes):
-- minutes the client waits after this step before the next sequential step starts. The staff
-- member is free during the gap; the visit (and the package's total length) grows by it.
-- 0 = back to back (the old behaviour for every existing row).
ALTER TABLE visit_package_steps ADD COLUMN IF NOT EXISTS gap_after_minutes INT NOT NULL DEFAULT 0;
ALTER TABLE visit_package_steps DROP CONSTRAINT IF EXISTS chk_package_step_gap;
ALTER TABLE visit_package_steps ADD CONSTRAINT chk_package_step_gap CHECK (gap_after_minutes BETWEEN 0 AND 720);
