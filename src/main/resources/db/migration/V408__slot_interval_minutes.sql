-- Salon-configurable start-time grid for online booking (Ayarlar > Onlayn rezerv > Vaxt addımı).
-- Start times are offered every slot_interval_minutes, counted from the day's opening time.
-- Replaces the per-service booking_interval for the grid (that column stays, unused by the engine).
-- See docs/availability-algorithm.md.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS slot_interval_minutes INTEGER NOT NULL DEFAULT 15;
ALTER TABLE businesses DROP CONSTRAINT IF EXISTS chk_slot_interval_minutes;
ALTER TABLE businesses ADD CONSTRAINT chk_slot_interval_minutes
    CHECK (slot_interval_minutes IN (5, 10, 15, 20, 25, 30));

-- The slot cache (V134) must invalidate when any input of the engine's policy changes:
-- the step, and both pairs of lead-time / horizon columns the engine now reads.
DROP TRIGGER IF EXISTS availability_businesses ON businesses;
CREATE TRIGGER availability_businesses
    AFTER UPDATE OF timezone, min_booking_notice_minutes, max_booking_days_ahead, online_booking_enabled,
        allow_online_booking, suspended_at, slot_interval_minutes, min_lead_time_minutes, max_advance_days
    ON businesses FOR EACH ROW EXECUTE FUNCTION availability_changed('self');
