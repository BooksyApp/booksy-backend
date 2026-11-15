-- User-facing support: a ticket a customer, salon owner, team member or signed-out visitor
-- opens, and ops resolves in the back office. Separate from abuse_cases, which are
-- moderation decisions about an account and are never shown to the person concerned.
CREATE TABLE support_tickets (
    id                 BIGSERIAL PRIMARY KEY,
    ref                VARCHAR(16)  NOT NULL UNIQUE,            -- BQ-48213, what people quote
    requester_type     VARCHAR(20)  NOT NULL,                   -- CUSTOMER | BUSINESS_OWNER | STAFF | GUEST
    user_id            BIGINT,
    business_id        BIGINT,
    email              VARCHAR(255) NOT NULL,
    name               VARCHAR(255),
    category           VARCHAR(20)  NOT NULL,
    subject            VARCHAR(200) NOT NULL,
    status             VARCHAR(20)  NOT NULL DEFAULT 'NEW',
    priority           VARCHAR(10)  NOT NULL DEFAULT 'NORMAL',
    assignee           VARCHAR(255),
    related_booking_id BIGINT,
    locale             VARCHAR(8)   NOT NULL DEFAULT 'en',
    last_author_type   VARCHAR(10)  NOT NULL DEFAULT 'USER',
    last_message_at    TIMESTAMP    NOT NULL DEFAULT now(),
    created_at         TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at         TIMESTAMP    NOT NULL DEFAULT now(),
    resolved_at        TIMESTAMP
);
CREATE INDEX idx_support_tickets_user ON support_tickets (user_id);
CREATE INDEX idx_support_tickets_business ON support_tickets (business_id);
CREATE INDEX idx_support_tickets_status ON support_tickets (status, last_message_at);

-- Attachments are deliberately not here yet: they need the upload pipeline (virus scan,
-- per-ticket access control) and a ticket is useful without them.
CREATE TABLE support_messages (
    id          BIGSERIAL PRIMARY KEY,
    ticket_id   BIGINT       NOT NULL REFERENCES support_tickets (id) ON DELETE CASCADE,
    author_type VARCHAR(10)  NOT NULL,                          -- USER | ADMIN | SYSTEM
    author_id   BIGINT,
    author_name VARCHAR(255),
    body        TEXT         NOT NULL,
    internal    BOOLEAN      NOT NULL DEFAULT FALSE,            -- an ops-only note, never shown to the requester
    created_at  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX idx_support_messages_ticket ON support_messages (ticket_id, created_at);
