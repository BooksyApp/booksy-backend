-- Growth tracking (2026-12-05): customer funnel on the web, channel attribution, short links.
-- No IP, e-mail or phone anywhere: anon_id is a random UUID made by the browser, origin is only a label.

-- The short-link code (?s=<code>) a visitor arrived with, kept on every event of that visitor (first touch).
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS link_code VARCHAR(12);
CREATE INDEX IF NOT EXISTS idx_funnel_events_app_created ON funnel_events (app, created_at);
CREATE INDEX IF NOT EXISTS idx_funnel_events_link_code ON funnel_events (link_code) WHERE link_code IS NOT NULL;

CREATE TABLE IF NOT EXISTS short_links (
    id           BIGSERIAL PRIMARY KEY,
    code         VARCHAR(8)   NOT NULL,
    label        VARCHAR(120) NOT NULL,
    target_path  VARCHAR(500) NOT NULL,
    utm_source   VARCHAR(64),
    utm_medium   VARCHAR(64),
    utm_campaign VARCHAR(64),
    created_by   VARCHAR(255),
    created_at   TIMESTAMP    NOT NULL DEFAULT now(),
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_short_links_code UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS short_link_clicks (
    id     BIGSERIAL PRIMARY KEY,
    code   VARCHAR(8)  NOT NULL,
    at     TIMESTAMP   NOT NULL DEFAULT now(),
    origin VARCHAR(8),
    device VARCHAR(8)
);
CREATE INDEX IF NOT EXISTS idx_short_link_clicks_code_at ON short_link_clicks (code, at);
