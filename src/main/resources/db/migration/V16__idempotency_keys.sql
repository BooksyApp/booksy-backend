-- #160: only BookingController.createBooking had idempotency. A retried
-- POST /api/sales, /api/payment-confirmation, /api/clients/... or /api/invitations
-- created a duplicate. Clients now send an Idempotency-Key header; the first response's
-- resource id is recorded here and replayed on any retry with the same key.
CREATE TABLE idempotency_keys (
    scope       VARCHAR(64)  NOT NULL,
    idem_key    VARCHAR(255) NOT NULL,
    response_id BIGINT       NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    PRIMARY KEY (scope, idem_key)
);
CREATE INDEX idx_idempotency_keys_created_at ON idempotency_keys (created_at);
