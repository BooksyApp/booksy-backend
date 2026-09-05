-- #279: without a waitlist, a fully-booked business silently loses demand instead of
-- capturing it, and popular staff/slots create no recoverable signal for the salon.
-- A waitlist entry represents "I want this service on this date, notify me if a slot
-- opens" — staff_id is optional (null = any staff member for that service).
CREATE TABLE waitlist_entries (
    id                BIGSERIAL PRIMARY KEY,
    business_id       BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id          BIGINT REFERENCES staff (id) ON DELETE SET NULL,
    service_id        BIGINT       NOT NULL REFERENCES services (id) ON DELETE CASCADE,
    client_name       VARCHAR(255) NOT NULL,
    client_email      VARCHAR(255) NOT NULL,
    client_phone      VARCHAR(50),
    preferred_date    DATE         NOT NULL,
    status            VARCHAR(20)  NOT NULL DEFAULT 'WAITING',   -- WAITING, NOTIFIED, EXPIRED, CANCELLED
    created_at        TIMESTAMP    DEFAULT NOW(),
    updated_at        TIMESTAMP    DEFAULT NOW(),
    CONSTRAINT chk_waitlist_status CHECK (status IN ('WAITING', 'NOTIFIED', 'EXPIRED', 'CANCELLED'))
);

CREATE INDEX idx_waitlist_lookup ON waitlist_entries (business_id, service_id, preferred_date, status);
