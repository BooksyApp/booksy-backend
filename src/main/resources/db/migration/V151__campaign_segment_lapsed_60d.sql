-- R02 L-10: "not visited in 60+ days" as a campaign segment, next to LAPSED_90D.
ALTER TABLE marketing_campaigns DROP CONSTRAINT IF EXISTS chk_campaign_segment;
ALTER TABLE marketing_campaigns ADD CONSTRAINT chk_campaign_segment
    CHECK (segment IN ('LAPSED_60D', 'LAPSED_90D', 'TOP_SPENDERS'));
