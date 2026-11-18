-- FG-W2-09: the salon's time-slot offers, on top of the per-service discount.
--   QUIET        a weekday and a clock window, e.g. Tuesday 10:00-14:00 at 20% off.
--   LAST_MINUTE  a slot today that starts within hours_ahead of now, at percent off.
-- Only one offer applies to a booking: the best one (the largest percent), and it does not
-- stack with the service discount, which is kept only when it is the better price.
CREATE TABLE IF NOT EXISTS slot_discounts (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL,
    kind        VARCHAR(16)  NOT NULL,
    weekday     SMALLINT,
    start_time  TIME,
    end_time    TIME,
    hours_ahead INTEGER,
    percent     NUMERIC(5, 2) NOT NULL,
    active      BOOLEAN      NOT NULL DEFAULT true,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_slot_discount_kind    CHECK (kind IN ('QUIET', 'LAST_MINUTE')),
    CONSTRAINT chk_slot_discount_percent CHECK (percent > 0 AND percent <= 90),
    CONSTRAINT chk_slot_discount_quiet   CHECK (kind <> 'QUIET' OR (weekday BETWEEN 1 AND 7 AND start_time < end_time)),
    CONSTRAINT chk_slot_discount_last    CHECK (kind <> 'LAST_MINUTE' OR hours_ahead BETWEEN 1 AND 72)
);

CREATE INDEX IF NOT EXISTS idx_slot_discounts_business ON slot_discounts (business_id) WHERE active;
