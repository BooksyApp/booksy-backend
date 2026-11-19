-- SMS / WhatsApp channels behind provider interfaces, a test outbox, STOP handling,
-- channel fallback tracking and the AI receptionist switch.

-- Every message that went through a provider (or the test sink). For provider 'test' the row IS the
-- message (admin "Test outbox"); for a real provider it is the delivery log (recipient masked).
CREATE TABLE IF NOT EXISTS message_outbox (
    id              BIGSERIAL PRIMARY KEY,
    business_id     BIGINT REFERENCES businesses (id) ON DELETE SET NULL,
    channel         VARCHAR(12)  NOT NULL,
    provider        VARCHAR(16)  NOT NULL,
    kind            VARCHAR(16)  NOT NULL,
    recipient       VARCHAR(40)  NOT NULL,
    body            TEXT         NOT NULL,
    template_name   VARCHAR(64),
    template_params TEXT,
    encoding        VARCHAR(8),
    segments        INTEGER      NOT NULL DEFAULT 1,
    status          VARCHAR(16)  NOT NULL,
    error           VARCHAR(300),
    booking_id      BIGINT,
    created_at      TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_message_outbox_created ON message_outbox (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_message_outbox_business ON message_outbox (business_id, created_at DESC);

-- A phone that replied STOP: no SMS from any salon, whether or not it is a client yet.
CREATE TABLE IF NOT EXISTS sms_opt_outs (
    phone_digits VARCHAR(20) PRIMARY KEY,
    source       VARCHAR(16) NOT NULL DEFAULT 'STOP',
    created_at   TIMESTAMP   NOT NULL DEFAULT now()
);

-- One row per channel attempt of a booking reminder. The partial unique index is the dedupe:
-- a booking can have only one SENT reminder, however many paths try.
CREATE TABLE IF NOT EXISTS reminder_deliveries (
    id         BIGSERIAL PRIMARY KEY,
    booking_id BIGINT      NOT NULL,
    channel    VARCHAR(12) NOT NULL,
    status     VARCHAR(10) NOT NULL,
    reason     VARCHAR(120),
    created_at TIMESTAMP   NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_reminder_deliveries_booking ON reminder_deliveries (booking_id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_reminder_deliveries_sent ON reminder_deliveries (booking_id) WHERE status = 'SENT';

ALTER TABLE business_notification_settings ADD COLUMN IF NOT EXISTS whatsapp_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE business_notification_settings ADD COLUMN IF NOT EXISTS channel_order VARCHAR(60) NOT NULL DEFAULT 'push,whatsapp,sms,email';
ALTER TABLE business_notification_settings ADD COLUMN IF NOT EXISTS ai_receptionist_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE clients ADD COLUMN IF NOT EXISTS allow_whatsapp_notifications BOOLEAN;

-- A proposal the AI receptionist made; it becomes a booking only when the customer confirms it.
CREATE TABLE IF NOT EXISTS ai_proposals (
    token       VARCHAR(40) PRIMARY KEY,
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    email       VARCHAR(255) NOT NULL,
    action      VARCHAR(12)  NOT NULL,
    payload     TEXT         NOT NULL,
    summary     VARCHAR(400) NOT NULL,
    expires_at  TIMESTAMP    NOT NULL,
    consumed_at TIMESTAMP,
    created_at  TIMESTAMP    NOT NULL DEFAULT now()
);

-- Platform settings (secrets are write-only in the admin: shown as a hint, never returned).
-- sms.provider / whatsapp.provider: off | test | http / cloud. Off until someone chooses.
INSERT INTO platform_settings (key, value) VALUES
    ('sms.provider', 'off'),
    ('sms.http_base_url', ''),
    ('sms.http_sender', ''),
    ('sms.http_api_key', ''),
    ('sms.inbound_secret', ''),
    ('whatsapp.provider', 'off'),
    ('whatsapp.phone_number_id', ''),
    ('whatsapp.token', ''),
    ('whatsapp.reminder_template', 'booking_reminder'),
    ('ai.anthropic_api_key', ''),
    ('ai.enabled', 'true')
ON CONFLICT (key) DO NOTHING;
