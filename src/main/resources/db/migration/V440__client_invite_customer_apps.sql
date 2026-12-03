-- A salon adds a client with an email: the client is invited to register as a booqi customer.
-- invite_sent_at throttles that mail to once per client per 7 days.
ALTER TABLE clients ADD COLUMN IF NOT EXISTS invite_sent_at TIMESTAMPTZ;

-- Customer app store links (the Business ones are app.ios_url / app.android_url). Insert only if missing.
INSERT INTO platform_settings (key, value) VALUES
    ('app.customer_ios_url', 'https://apps.apple.com/az/app/id6839346525'),
    ('app.customer_android_url', 'https://play.google.com/apps/testing/az.booqi.app'),
    ('app.customer_android_optin_url', '')
ON CONFLICT (key) DO NOTHING;

-- The Android tester queue now serves both apps: one request per (email, app).
ALTER TABLE android_tester_requests ADD COLUMN IF NOT EXISTS app VARCHAR(10) NOT NULL DEFAULT 'BUSINESS';
ALTER TABLE android_tester_requests DROP CONSTRAINT IF EXISTS chk_android_tester_app;
ALTER TABLE android_tester_requests ADD CONSTRAINT chk_android_tester_app CHECK (app IN ('BUSINESS', 'CUSTOMER'));
DROP INDEX IF EXISTS uq_android_tester_email;
CREATE UNIQUE INDEX IF NOT EXISTS uq_android_tester_email_app ON android_tester_requests (lower(email), app);
