-- FG-W5-01: a monthly revenue and bookings target per team member. One row per member per
-- month (month = its first day). The owner or a manager sets them; the hub shows them against
-- what the member actually booked and was paid for that month.

CREATE TABLE staff_monthly_targets (
    id              BIGSERIAL PRIMARY KEY,
    business_id     BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id        BIGINT        NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    month           DATE          NOT NULL,
    revenue_target  NUMERIC(10, 2) NOT NULL DEFAULT 0 CHECK (revenue_target >= 0),
    bookings_target INTEGER       NOT NULL DEFAULT 0 CHECK (bookings_target >= 0),
    updated_at      TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_staff_monthly_targets UNIQUE (business_id, staff_id, month)
);
