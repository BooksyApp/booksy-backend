-- #257: business hours were a pure 7-row weekly recurring table with no per-date
-- override — a single holiday or early close could never be enforced by the booking
-- flow. PM design call (2026-09-05): per-business date-range exceptions, one-off only
-- (no recurring-annual-holiday rule for v1).
CREATE TABLE business_hours_exceptions (
    id               BIGSERIAL PRIMARY KEY,
    business_id      BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    start_date       DATE        NOT NULL,
    end_date         DATE        NOT NULL,
    is_closed        BOOLEAN     NOT NULL DEFAULT true,
    open_time        TIME,   -- only meaningful when is_closed = false (custom hours that day)
    close_time       TIME,
    notes            VARCHAR(255),
    created_at       TIMESTAMP   DEFAULT NOW(),
    updated_at       TIMESTAMP   DEFAULT NOW(),
    CONSTRAINT chk_business_hours_exception_dates CHECK (start_date <= end_date),
    CONSTRAINT chk_business_hours_exception_open_time
        CHECK (is_closed = true OR (open_time IS NOT NULL AND close_time IS NOT NULL AND open_time < close_time))
);

CREATE INDEX idx_business_hours_exceptions_business_dates
    ON business_hours_exceptions (business_id, start_date, end_date);
