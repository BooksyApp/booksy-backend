-- UX-2: a customer who picks a time in the web booking flow holds that slot for five
-- minutes while they confirm or sign in. Short-lived by design: rows are ignored once
-- expires_at has passed and swept by a scheduled job.
CREATE TABLE slot_holds (
    id               UUID PRIMARY KEY,
    business_id      BIGINT      NOT NULL,
    staff_id         BIGINT,
    service_ids      TEXT        NOT NULL,
    appointment_date DATE        NOT NULL,
    start_time       TIME        NOT NULL,
    end_time         TIME        NOT NULL,
    holder_key       VARCHAR(64) NOT NULL,
    expires_at       TIMESTAMPTZ NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_slot_holds_lookup ON slot_holds (business_id, appointment_date);
CREATE INDEX idx_slot_holds_holder ON slot_holds (holder_key);
CREATE INDEX idx_slot_holds_expiry ON slot_holds (expires_at);
