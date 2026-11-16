-- Test accounts: their email goes to a separate sink (Mailpit), never to the real SMTP
-- provider, so QA does not burn the sending quota. A test salon is also hidden from the
-- public marketplace. Who counts as a test account: the flag below, or an address that
-- matches the patterns / exact list in platform_settings 'mail.test_recipients'.
ALTER TABLE users ADD COLUMN IF NOT EXISTS is_test BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS is_test BOOLEAN NOT NULL DEFAULT FALSE;
-- 'test_sink' | 'test_suppressed' | NULL (went to the real SMTP)
ALTER TABLE notification_log ADD COLUMN IF NOT EXISTS routed_to VARCHAR(20);

INSERT INTO platform_settings (key, value) VALUES
    ('mail.test_recipients', '*@staging.getbooqi.tech, *@booqi.test, *@example.com, *+test@*')
ON CONFLICT (key) DO NOTHING;
