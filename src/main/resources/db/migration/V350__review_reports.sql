-- A salon can never delete or hide a review; it can only open a case. Platform admins decide.
CREATE TABLE review_reports (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID        NOT NULL DEFAULT gen_random_uuid(),
    review_id   BIGINT      NOT NULL REFERENCES reviews(id) ON DELETE CASCADE,
    business_id BIGINT      NOT NULL,
    reason      VARCHAR(20) NOT NULL,          -- SPAM | ABUSE | FAKE | PERSONAL_DATA | OTHER
    comment     TEXT,
    status      VARCHAR(10) NOT NULL DEFAULT 'OPEN',   -- OPEN | REVIEWING | CLOSED
    resolution  VARCHAR(10),                   -- HIDDEN | REJECTED (when CLOSED)
    admin_note  TEXT,
    created_at  TIMESTAMP   NOT NULL DEFAULT now(),
    resolved_at TIMESTAMP
);
CREATE UNIQUE INDEX uq_review_reports_public ON review_reports (public_id);
-- one open case per review per salon
CREATE UNIQUE INDEX uq_review_reports_open ON review_reports (review_id, business_id) WHERE status <> 'CLOSED';
CREATE INDEX ix_review_reports_status ON review_reports (status, created_at);
