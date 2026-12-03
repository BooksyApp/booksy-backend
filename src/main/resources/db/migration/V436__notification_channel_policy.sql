-- Channel policy (founder, 2026-12-04): SMS and WhatsApp do not exist yet, the default channel is email,
-- a recipient with the mobile app gets push instead, and only the platform admin controls channels.

-- Salons can no longer turn channels on; what they had saved for SMS/WhatsApp is switched off.
UPDATE business_notification_settings SET sms_enabled = FALSE, whatsapp_enabled = FALSE
WHERE sms_enabled OR whatsapp_enabled;

-- Platform-wide switches, admin only. Stay 'false' until a provider really exists.
INSERT INTO platform_settings (key, value) VALUES ('notify.sms_enabled', 'false')
ON CONFLICT (key) DO NOTHING;
INSERT INTO platform_settings (key, value) VALUES ('notify.whatsapp_enabled', 'false')
ON CONFLICT (key) DO NOTHING;

-- Per-salon override set by the admin only (a row means "the admin decided"; no row = platform default).
CREATE TABLE IF NOT EXISTS business_notification_channel_overrides (
    business_id  BIGINT PRIMARY KEY REFERENCES businesses (id) ON DELETE CASCADE,
    push_enabled  BOOLEAN NOT NULL DEFAULT TRUE,
    email_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by   VARCHAR(320),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_channel_override_one_on CHECK (push_enabled OR email_enabled)
);

-- Which channel a notification_log row went out on (EMAIL for everything before this migration).
ALTER TABLE notification_log ADD COLUMN IF NOT EXISTS channel VARCHAR(12) NOT NULL DEFAULT 'EMAIL';
