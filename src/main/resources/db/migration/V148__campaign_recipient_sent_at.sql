-- Per-salon daily campaign cap: when each recipient was actually sent, so "how many did this
-- salon send today" is one count. Nullable: older SENT rows simply have no time.
ALTER TABLE marketing_campaign_recipients ADD COLUMN IF NOT EXISTS sent_at TIMESTAMP;
CREATE INDEX IF NOT EXISTS idx_campaign_recipients_sent_at
    ON marketing_campaign_recipients (sent_at) WHERE sent_at IS NOT NULL;
