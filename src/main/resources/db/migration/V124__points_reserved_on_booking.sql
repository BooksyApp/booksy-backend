-- UX-26: a customer can spend loyalty points when booking. The points are taken off the
-- balance at once (ledger reason RESERVE_BOOKING, so they cannot be spent twice), recorded
-- on the appointment with their money value at that moment, and either
--   * applied by the till as a POINTS tender when the visit is checked out (points_settled), or
--   * given back if the booking is cancelled first (points_released) — by the trigger below,
--     so every cancel path (customer, salon, deposit sweep, payment recovery) is covered.

ALTER TABLE appointments ADD COLUMN IF NOT EXISTS points_reserved BIGINT NOT NULL DEFAULT 0;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS points_value NUMERIC(10, 2) NOT NULL DEFAULT 0;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS points_settled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS points_released BOOLEAN NOT NULL DEFAULT FALSE;

CREATE OR REPLACE FUNCTION release_points_on_cancel() RETURNS TRIGGER AS $$
DECLARE
    acct BIGINT;
BEGIN
    IF NEW.status IN ('CANCELLED', 'NO_SHOW') AND OLD.status IS DISTINCT FROM NEW.status
       AND OLD.points_reserved > 0 AND NOT OLD.points_settled AND NOT OLD.points_released THEN
        SELECT id INTO acct FROM loyalty_accounts
         WHERE business_id = NEW.business_id AND client_id = NEW.client_id;
        IF acct IS NOT NULL THEN
            INSERT INTO loyalty_ledger (account_id, delta, reason, appointment_id)
            VALUES (acct, OLD.points_reserved, 'RELEASE_BOOKING', NEW.id);
            UPDATE loyalty_accounts
               SET points_balance = points_balance + OLD.points_reserved, updated_at = NOW()
             WHERE id = acct;
        END IF;
        NEW.points_released := TRUE;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS appointments_release_points ON appointments;
CREATE TRIGGER appointments_release_points BEFORE UPDATE OF status ON appointments
    FOR EACH ROW EXECUTE FUNCTION release_points_on_cancel();
