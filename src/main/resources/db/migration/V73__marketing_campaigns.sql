-- salon-hub #46: MarketingPage was 100% static demo data with no backend at all —
-- hardcoded campaign names, hardcoded open rates, hardcoded revenue. This is the schema
-- behind real campaigns.
--
-- A campaign is aimed at a SEGMENT rather than a hand-picked list, because the two things
-- a salon actually wants to do are "win back the people who stopped coming" and "look
-- after the people who spend the most". Both are queries, not lists, and go stale the
-- moment they are copied.

CREATE TABLE IF NOT EXISTS marketing_campaigns (
    id              BIGSERIAL PRIMARY KEY,
    business_id     BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name            VARCHAR(255) NOT NULL,
    channel         VARCHAR(10)  NOT NULL,          -- EMAIL | SMS
    segment         VARCHAR(30)  NOT NULL,          -- LAPSED_90D | TOP_SPENDERS
    subject         VARCHAR(255),                   -- EMAIL only
    body            TEXT         NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    scheduled_at    TIMESTAMP,
    sent_at         TIMESTAMP,
    recipient_count INTEGER      NOT NULL DEFAULT 0,
    created_at      TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at      TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT chk_campaign_channel CHECK (channel IN ('EMAIL','SMS')),
    CONSTRAINT chk_campaign_segment CHECK (segment IN ('LAPSED_90D','TOP_SPENDERS')),
    CONSTRAINT chk_campaign_status  CHECK (status IN ('DRAFT','QUEUED','SENT','FAILED','CANCELLED'))
);

CREATE INDEX IF NOT EXISTS idx_marketing_campaigns_business
    ON marketing_campaigns (business_id, created_at DESC);

-- The recipient list is materialised when the campaign is queued, not recomputed later:
-- a segment is a moving target, and "who did we actually contact" has to stay answerable
-- after the fact.
CREATE TABLE IF NOT EXISTS marketing_campaign_recipients (
    id          BIGSERIAL PRIMARY KEY,
    campaign_id BIGINT       NOT NULL REFERENCES marketing_campaigns (id) ON DELETE CASCADE,
    client_id   BIGINT,
    email       VARCHAR(255),
    phone       VARCHAR(50),
    status      VARCHAR(20)  NOT NULL DEFAULT 'QUEUED',   -- QUEUED | SENT | FAILED | SKIPPED
    error       VARCHAR(500),
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT chk_campaign_recipient_status CHECK (status IN ('QUEUED','SENT','FAILED','SKIPPED'))
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_campaign_recipient
    ON marketing_campaign_recipients (campaign_id, client_id);
CREATE INDEX IF NOT EXISTS idx_campaign_recipients_status
    ON marketing_campaign_recipients (campaign_id, status);
