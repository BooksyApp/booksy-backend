-- Wow v2 analytics (2026-12-06). Anonymous only: no IP, no e-mail, no phone, no user-agent string is stored.
-- 1) Beacon fields on funnel_events: coarse OS / browser family / device type, a per-visit session id and,
--    on salon_view events, the salon's public id (so "most viewed salons" works). All optional.
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS os              VARCHAR(12);
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS browser         VARCHAR(16);
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS device_type     VARCHAR(8);
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS session_id      UUID;
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS salon_public_id UUID;
CREATE INDEX IF NOT EXISTS idx_funnel_events_session ON funnel_events (session_id) WHERE session_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_funnel_events_salon_view ON funnel_events (salon_public_id, created_at)
    WHERE salon_public_id IS NOT NULL;

-- 2) What people search for on the customer site. Query text only (lower-cased, trimmed, 80 chars, no digits
--    runs / e-mails); no IP, no user id, no device id. Purged after 30 days by SearchLogService.
CREATE TABLE IF NOT EXISTS search_log (
    id          BIGSERIAL PRIMARY KEY,
    at          TIMESTAMP   NOT NULL DEFAULT now(),
    query_norm  VARCHAR(80) NOT NULL,
    results     INTEGER     NOT NULL,
    origin      VARCHAR(8)
);
CREATE INDEX IF NOT EXISTS idx_search_log_at ON search_log (at);
