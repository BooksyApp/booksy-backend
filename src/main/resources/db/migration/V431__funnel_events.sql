-- Acquisition funnel (2026-12-03): anonymous steps the salon apps and the landing report
-- (app_open, welcome_shown, register_form_started, ...). No IP, no email, no phone: anon_id is a
-- random UUID the client made up. Server-side steps (sign-up, email verified, salon created,
-- approved, first booking/staff invite) are not stored here; they are counted from their own tables.
CREATE TABLE IF NOT EXISTS funnel_events (
    id           BIGSERIAL PRIMARY KEY,
    event        VARCHAR(40) NOT NULL,
    app          VARCHAR(20) NOT NULL,
    platform     VARCHAR(16),
    app_version  VARCHAR(32),
    anon_id      UUID        NOT NULL,
    source       VARCHAR(64),
    utm_source   VARCHAR(64),
    utm_medium   VARCHAR(64),
    utm_campaign VARCHAR(64),
    user_id      BIGINT,
    business_id  BIGINT,
    created_at   TIMESTAMP   NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_funnel_events_event_created ON funnel_events (event, created_at);
CREATE INDEX IF NOT EXISTS idx_funnel_events_created ON funnel_events (created_at);
