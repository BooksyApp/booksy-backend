-- A booking made with a promo code now takes one of the code's uses when it is made
-- (PromoService.reserve), instead of only at the till. promo_reserved records that, so the
-- till does not count it again and a cancellation can give the use back.

ALTER TABLE appointments ADD COLUMN IF NOT EXISTS promo_reserved BOOLEAN NOT NULL DEFAULT FALSE;

CREATE OR REPLACE FUNCTION release_promo_on_cancel() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.status = 'CANCELLED' AND OLD.status IS DISTINCT FROM 'CANCELLED'
       AND OLD.promo_reserved AND OLD.promo_code IS NOT NULL THEN
        UPDATE promo_codes SET uses = GREATEST(uses - 1, 0), updated_at = NOW()
         WHERE business_id = NEW.business_id AND code = OLD.promo_code;
        NEW.promo_reserved := FALSE;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS appointments_release_promo ON appointments;
CREATE TRIGGER appointments_release_promo BEFORE UPDATE OF status ON appointments
    FOR EACH ROW EXECUTE FUNCTION release_promo_on_cancel();
