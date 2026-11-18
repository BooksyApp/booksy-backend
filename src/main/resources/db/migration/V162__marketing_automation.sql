-- FG-W2-08: automatic birthday and win-back messages. One settings row per salon, plus a log
-- of what was already queued so a client gets each message once per cycle (birthday: once per
-- year; win-back: once per lapse, keyed by the date of the last visit).
CREATE TABLE IF NOT EXISTS marketing_automation_settings (
    business_id         BIGINT PRIMARY KEY REFERENCES businesses (id) ON DELETE CASCADE,
    birthday_enabled    BOOLEAN      NOT NULL DEFAULT FALSE,
    birthday_days_before INT         NOT NULL DEFAULT 3 CHECK (birthday_days_before BETWEEN 0 AND 30),
    birthday_subject    VARCHAR(200),
    birthday_body       TEXT,
    winback_enabled     BOOLEAN      NOT NULL DEFAULT FALSE,
    winback_days_after  INT          NOT NULL DEFAULT 60 CHECK (winback_days_after BETWEEN 14 AND 365),
    winback_subject     VARCHAR(200),
    winback_body        TEXT,
    last_run_date       DATE,
    updated_at          TIMESTAMP    NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS marketing_automation_sends (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    client_id   BIGINT      NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    kind        VARCHAR(20) NOT NULL CHECK (kind IN ('BIRTHDAY', 'WINBACK')),
    cycle_key   VARCHAR(20) NOT NULL,
    campaign_id BIGINT      REFERENCES marketing_campaigns (id) ON DELETE SET NULL,
    created_at  TIMESTAMP   NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_marketing_automation_send UNIQUE (business_id, client_id, kind, cycle_key)
);
CREATE INDEX IF NOT EXISTS idx_marketing_automation_sends_recent
    ON marketing_automation_sends (business_id, created_at DESC);
