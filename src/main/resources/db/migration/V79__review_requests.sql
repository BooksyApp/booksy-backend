-- salon-hub "Request Reviews": which visits have already been asked about.
--
-- Without this the button would mail the same customers again on every click, and a
-- reminder that arrives four times is not a reminder. One row per appointment, so asking
-- is a one-time event per visit.
CREATE TABLE IF NOT EXISTS review_requests (
    appointment_id BIGINT PRIMARY KEY REFERENCES appointments (id) ON DELETE CASCADE,
    business_id    BIGINT    NOT NULL,
    requested_at   TIMESTAMP NOT NULL DEFAULT now()
);
