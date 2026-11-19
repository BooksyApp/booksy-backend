-- ADS-01: measured promotion delivery. Impressions are counted when a card was viewable (IAB/MRC),
-- clicks only with a signed served token; both are validated, deduplicated and kept raw.
--
-- Raw events: no foreign keys and created_at in every index, so the table can be range-partitioned
-- by created_at later without rewriting queries. Daily buckets use Asia/Baku (column "day").
CREATE TABLE IF NOT EXISTS promotion_events (
    id            BIGSERIAL PRIMARY KEY,
    promotion_id  BIGINT       NOT NULL,
    business_id   BIGINT       NOT NULL,
    kind          VARCHAR(10)  NOT NULL CHECK (kind IN ('IMPRESSION', 'CLICK')),
    placement     VARCHAR(16)  NOT NULL,
    position      INTEGER      NOT NULL DEFAULT 0,
    viewer_key    VARCHAR(64)  NOT NULL,
    anon_key      VARCHAR(64),
    ip_hash       VARCHAR(64),
    served_at     TIMESTAMPTZ  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    day           DATE         NOT NULL,
    window_bucket BIGINT       NOT NULL,
    valid         BOOLEAN      NOT NULL,
    reason        VARCHAR(24),
    flagged       BOOLEAN      NOT NULL DEFAULT FALSE,
    visible_ms    INTEGER
);

CREATE INDEX IF NOT EXISTS idx_promotion_events_promo_time ON promotion_events (promotion_id, created_at);
CREATE INDEX IF NOT EXISTS idx_promotion_events_viewer ON promotion_events (viewer_key, kind, created_at) WHERE valid;
CREATE INDEX IF NOT EXISTS idx_promotion_events_anon ON promotion_events (anon_key, kind, created_at) WHERE valid AND anon_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_promotion_events_created_brin ON promotion_events USING brin (created_at);

-- The database, not the application, guarantees one counted event per viewer and 30-minute bucket.
CREATE UNIQUE INDEX IF NOT EXISTS uq_promotion_events_dedupe ON promotion_events
    (promotion_id, kind, viewer_key, (CASE WHEN kind = 'CLICK' THEN '' ELSE placement END), window_bucket)
    WHERE valid;

-- Daily aggregate (existing promotion_stats: impressions/clicks are now the VALID counts only).
ALTER TABLE promotion_stats ADD COLUMN IF NOT EXISTS unique_viewers       BIGINT NOT NULL DEFAULT 0;
ALTER TABLE promotion_stats ADD COLUMN IF NOT EXISTS flagged_clicks       BIGINT NOT NULL DEFAULT 0;
ALTER TABLE promotion_stats ADD COLUMN IF NOT EXISTS filtered_impressions BIGINT NOT NULL DEFAULT 0;
ALTER TABLE promotion_stats ADD COLUMN IF NOT EXISTS filtered_clicks      BIGINT NOT NULL DEFAULT 0;
ALTER TABLE promotion_stats ADD COLUMN IF NOT EXISTS duplicate_impressions BIGINT NOT NULL DEFAULT 0;
ALTER TABLE promotion_stats ADD COLUMN IF NOT EXISTS duplicate_clicks     BIGINT NOT NULL DEFAULT 0;

-- Last-click attribution: one row per booking credited to a promotion.
CREATE TABLE IF NOT EXISTS promotion_attributions (
    booking_id    BIGINT PRIMARY KEY,
    promotion_id  BIGINT      NOT NULL,
    business_id   BIGINT      NOT NULL,
    click_event_id BIGINT,
    viewer_key    VARCHAR(64) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    day           DATE        NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_promotion_attr_promo ON promotion_attributions (promotion_id, created_at);
