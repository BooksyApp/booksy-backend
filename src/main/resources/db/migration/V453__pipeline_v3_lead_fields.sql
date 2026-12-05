-- Pipeline v3 (2026-12-05): dossier fields imported from the outreach CSVs. fitScore/fitReason/nextBest are computed, not stored.
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS lead_type         VARCHAR(200);
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS last_post_at      DATE;
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS posts_recently    VARCHAR(300);
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS how_they_book     VARCHAR(500);
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS team_signal       VARCHAR(500);
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS why_fit           TEXT;
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS sources           TEXT;
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS first_message     TEXT;
ALTER TABLE pipeline_leads ADD COLUMN IF NOT EXISTS followup_message  TEXT;
CREATE INDEX IF NOT EXISTS idx_pipeline_events_kind_at ON pipeline_events (kind, at) WHERE kind IN ('MESSAGE_SENT','REPLY');
