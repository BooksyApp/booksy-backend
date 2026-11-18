-- W2-51: campaign templates need two more segments. BIRTHDAY_THIS_MONTH feeds the birthday
-- template, ALL_CLIENTS the holiday templates (consent is applied at preview and queue).
ALTER TABLE marketing_campaigns DROP CONSTRAINT IF EXISTS chk_campaign_segment;
ALTER TABLE marketing_campaigns ADD CONSTRAINT chk_campaign_segment
    CHECK (segment IN ('LAPSED_60D', 'LAPSED_90D', 'TOP_SPENDERS', 'BIRTHDAY_THIS_MONTH', 'ALL_CLIENTS') OR segment LIKE 'TAG:%');
