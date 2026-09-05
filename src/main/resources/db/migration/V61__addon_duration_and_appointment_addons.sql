-- #272: Addon had no duration column and no code path in `booking` ever added an
-- addon's price to an appointment total or its duration to the booked slot — the
-- addon CRUD API was fully functional but never affected what a customer was
-- charged or how long the slot was blocked.
ALTER TABLE addons ADD COLUMN duration INTEGER NOT NULL DEFAULT 0;

-- Records which addons were selected for a given appointment, with a price/duration
-- SNAPSHOT at booking time (an addon's price changing later must not retroactively
-- change what a past appointment was charged).
CREATE TABLE appointment_addons (
    id            BIGSERIAL PRIMARY KEY,
    appointment_id BIGINT        NOT NULL REFERENCES appointments (id) ON DELETE CASCADE,
    addon_id      BIGINT         NOT NULL REFERENCES addons (id) ON DELETE RESTRICT,
    addon_name    VARCHAR(255),
    price         DECIMAL(10, 2) NOT NULL DEFAULT 0,
    duration      INTEGER        NOT NULL DEFAULT 0,
    created_at    TIMESTAMP      DEFAULT NOW()
);

CREATE INDEX idx_appointment_addons_appointment_id ON appointment_addons (appointment_id);
