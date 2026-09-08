-- The back office could spot abuse and do nothing about it.
--
-- Risk signals were a page of read-only queries: a referral that looks farmed, a gift card
-- drained the day it was issued. Someone would look, form an opinion, and close the tab —
-- the next person to open the page saw the same rows with no idea they had been reviewed.
-- Three tables fix that: a case to track the investigation, an enforcement record so a
-- decision is a fact rather than a memory, and a blocklist so a banned person cannot
-- simply sign up again with the same phone.

CREATE TABLE IF NOT EXISTS abuse_cases (
    id           BIGSERIAL    PRIMARY KEY,
    -- 'user' | 'business' | 'review' | 'gift_card' | 'referral'
    subject_type VARCHAR(24)  NOT NULL,
    subject_id   VARCHAR(64)  NOT NULL,
    -- Which detector opened it, or 'manual'. Kept so a signal that produces nothing but
    -- dismissals can be found and turned off.
    signal       VARCHAR(64)  NOT NULL,
    summary      VARCHAR(500) NOT NULL,
    severity     VARCHAR(16)  NOT NULL DEFAULT 'MEDIUM',
    status       VARCHAR(16)  NOT NULL DEFAULT 'OPEN',
    opened_by    VARCHAR(255) NOT NULL,
    opened_at    TIMESTAMP    NOT NULL DEFAULT now(),
    assigned_to  VARCHAR(255),
    resolved_by  VARCHAR(255),
    resolved_at  TIMESTAMP,
    -- What was decided and why, in words. The single most useful field here.
    resolution   TEXT,

    CONSTRAINT chk_abuse_case_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT chk_abuse_case_status   CHECK (status IN ('OPEN', 'INVESTIGATING', 'CONFIRMED', 'DISMISSED'))
);

CREATE INDEX IF NOT EXISTS idx_abuse_cases_open    ON abuse_cases (status, opened_at DESC);
CREATE INDEX IF NOT EXISTS idx_abuse_cases_subject ON abuse_cases (subject_type, subject_id);

-- One case, many things done to it. The timeline is what makes a decision reviewable
-- three months later when the person who made it has left.
CREATE TABLE IF NOT EXISTS abuse_case_events (
    id         BIGSERIAL    PRIMARY KEY,
    case_id    BIGINT       NOT NULL REFERENCES abuse_cases (id) ON DELETE CASCADE,
    actor      VARCHAR(255) NOT NULL,
    action     VARCHAR(64)  NOT NULL,
    detail     TEXT,
    created_at TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_abuse_case_events ON abuse_case_events (case_id, created_at);

-- Signing up again with a new address but the same phone is the cheapest way past a ban,
-- so the ban has to attach to something the person cannot change for free.
CREATE TABLE IF NOT EXISTS blocklist (
    id         BIGSERIAL    PRIMARY KEY,
    -- 'email' | 'phone' | 'domain'
    kind       VARCHAR(16)  NOT NULL,
    value      VARCHAR(255) NOT NULL,
    reason     VARCHAR(500),
    case_id    BIGINT       REFERENCES abuse_cases (id) ON DELETE SET NULL,
    created_by VARCHAR(255) NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT now(),
    active     BOOLEAN      NOT NULL DEFAULT true,

    CONSTRAINT chk_blocklist_kind CHECK (kind IN ('email', 'phone', 'domain')),
    CONSTRAINT uq_blocklist UNIQUE (kind, value)
);

CREATE INDEX IF NOT EXISTS idx_blocklist_active ON blocklist (kind, value) WHERE active;

-- A verified badge is the cheapest trust signal a marketplace has, and the platform had
-- no way to grant one — every salon looked exactly as legitimate as every other.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS verification_status VARCHAR(16) NOT NULL DEFAULT 'UNVERIFIED';
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS verified_at         TIMESTAMP;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS verified_by         VARCHAR(255);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS verification_notes  TEXT;

ALTER TABLE businesses DROP CONSTRAINT IF EXISTS chk_business_verification;
ALTER TABLE businesses ADD CONSTRAINT chk_business_verification
    CHECK (verification_status IN ('UNVERIFIED', 'PENDING', 'VERIFIED', 'REJECTED'));
