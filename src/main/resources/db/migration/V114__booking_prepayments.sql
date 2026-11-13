-- Paying a booking from a gift card when it is made, not at the till.
--
-- A customer who chose "Gift card" or "My wallet" used to have nothing taken: the code was
-- stored as a note, a made-up one was accepted, and the money could be spent elsewhere
-- before the visit. Now the amount is taken from the card at booking time and recorded
-- here, one row per card, so it can be put back exactly.
CREATE TABLE IF NOT EXISTS appointment_prepayments (
    id              BIGSERIAL PRIMARY KEY,
    appointment_id  BIGINT        NOT NULL REFERENCES appointments (id) ON DELETE CASCADE,
    gift_card_code  VARCHAR(64)   NOT NULL,
    amount          NUMERIC(10,2) NOT NULL CHECK (amount > 0),
    created_at      TIMESTAMP     NOT NULL DEFAULT NOW(),
    -- The till consumed it as part of this sale: the money is the salon's now.
    settled_sale_id BIGINT,
    -- The booking was cancelled and the money went back on the card.
    refunded_at     TIMESTAMP,
    CHECK (settled_sale_id IS NULL OR refunded_at IS NULL)
);
CREATE INDEX IF NOT EXISTS idx_appointment_prepayments_appt ON appointment_prepayments (appointment_id);

-- Refund on cancellation, in the database. A booking is cancelled from seven places (the
-- customer, the salon, an unpaid deposit timing out, payment recovery, a removed staff
-- member, …), some in raw SQL; a refund written into each would be missed by the next one
-- added. Here it cannot be. A no-show keeps the money, as it does for a deposit.
CREATE OR REPLACE FUNCTION refund_booking_prepayments(appt_id BIGINT) RETURNS VOID AS $$
BEGIN
    UPDATE gift_cards g
    SET balance    = g.balance + x.total,
        status     = CASE WHEN g.status = 'REDEEMED' THEN 'ACTIVE' ELSE g.status END,
        updated_at = NOW()
    FROM (
        SELECT gift_card_code, SUM(amount) AS total
        FROM appointment_prepayments
        WHERE appointment_id = appt_id AND refunded_at IS NULL AND settled_sale_id IS NULL
        GROUP BY gift_card_code
    ) x
    WHERE g.code = x.gift_card_code;

    UPDATE appointment_prepayments
    SET refunded_at = NOW()
    WHERE appointment_id = appt_id AND refunded_at IS NULL AND settled_sale_id IS NULL;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION trg_refund_prepayments_on_cancel() RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        PERFORM refund_booking_prepayments(OLD.id);
        RETURN OLD;
    END IF;
    IF NEW.status = 'CANCELLED' AND OLD.status IS DISTINCT FROM 'CANCELLED' THEN
        PERFORM refund_booking_prepayments(NEW.id);
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS refund_prepayments_on_cancel ON appointments;
CREATE TRIGGER refund_prepayments_on_cancel
    AFTER UPDATE OF status ON appointments
    FOR EACH ROW EXECUTE FUNCTION trg_refund_prepayments_on_cancel();

DROP TRIGGER IF EXISTS refund_prepayments_on_delete ON appointments;
CREATE TRIGGER refund_prepayments_on_delete
    BEFORE DELETE ON appointments
    FOR EACH ROW EXECUTE FUNCTION trg_refund_prepayments_on_cancel();

-- The till records the part paid online as its own tender, so the day's takings say how
-- much came in through gift cards at booking rather than calling it cash.
ALTER TABLE sale_payments DROP CONSTRAINT IF EXISTS chk_sale_payment_method;
ALTER TABLE sale_payments ADD CONSTRAINT chk_sale_payment_method CHECK (method IN
    ('CASH','CARD_TERMINAL','CHECK','GIFT_CARD','PACKAGE','MEMBERSHIP','POINTS','VISIT_REWARD','PREPAID'));
