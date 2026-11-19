-- FG-W4-04: two-way messaging between a customer and a salon. One thread per (salon, customer).
-- Plain text only; the body is capped at 1000 characters. public_id is what leaves the server.

CREATE TABLE IF NOT EXISTS message_threads (
    id                       BIGSERIAL PRIMARY KEY,
    public_id                UUID NOT NULL DEFAULT gen_random_uuid(),
    business_id              BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    customer_user_id         BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    customer_unread          INTEGER NOT NULL DEFAULT 0,
    salon_unread             INTEGER NOT NULL DEFAULT 0,
    last_message_at          TIMESTAMP,
    last_alert_customer_at   TIMESTAMP,
    last_alert_salon_at      TIMESTAMP,
    created_at               TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMP NOT NULL DEFAULT NOW(),
    CONSTRAINT ux_message_threads_pair UNIQUE (business_id, customer_user_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_message_threads_public_id ON message_threads (public_id);
CREATE INDEX IF NOT EXISTS ix_message_threads_customer ON message_threads (customer_user_id, last_message_at DESC);

CREATE TABLE IF NOT EXISTS message_thread_messages (
    id              BIGSERIAL PRIMARY KEY,
    public_id       UUID NOT NULL DEFAULT gen_random_uuid(),
    thread_id       BIGINT NOT NULL REFERENCES message_threads (id) ON DELETE CASCADE,
    business_id     BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    sender_side     VARCHAR(10) NOT NULL CHECK (sender_side IN ('CUSTOMER', 'SALON')),
    sender_user_id  BIGINT REFERENCES users (id) ON DELETE SET NULL,
    body            VARCHAR(1000) NOT NULL CHECK (char_length(body) BETWEEN 1 AND 1000),
    created_at      TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_message_thread_messages_public_id ON message_thread_messages (public_id);
CREATE INDEX IF NOT EXISTS ix_message_thread_messages_thread ON message_thread_messages (thread_id, id);
-- Hourly per-user rate limit reads this.
CREATE INDEX IF NOT EXISTS ix_message_thread_messages_sender ON message_thread_messages (sender_user_id, created_at);

CREATE TABLE IF NOT EXISTS message_reports (
    id               BIGSERIAL PRIMARY KEY,
    public_id        UUID NOT NULL DEFAULT gen_random_uuid(),
    thread_id        BIGINT NOT NULL REFERENCES message_threads (id) ON DELETE CASCADE,
    business_id      BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    reporter_side    VARCHAR(10) NOT NULL CHECK (reporter_side IN ('CUSTOMER', 'SALON')),
    reporter_user_id BIGINT REFERENCES users (id) ON DELETE SET NULL,
    reason           VARCHAR(500),
    created_at       TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_message_reports_public_id ON message_reports (public_id);
CREATE INDEX IF NOT EXISTS ix_message_reports_created ON message_reports (created_at DESC);
