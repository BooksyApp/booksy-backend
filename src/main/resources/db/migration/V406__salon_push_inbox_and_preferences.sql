-- Salon/team push notifications: an in-app inbox (what was sent, read / unread) and each
-- person's preferences (which event types reach them by push, in the inbox or by e-mail,
-- quiet hours, which specialists' bookings they follow, a low-stock level of their own).
-- device_tokens (V63) already holds the Expo / FCM / web-push tokens.
CREATE TABLE IF NOT EXISTS inbox_notifications (
    id BIGSERIAL PRIMARY KEY,
    owner_email VARCHAR(255) NOT NULL,
    business_id BIGINT,
    type VARCHAR(40) NOT NULL,
    title VARCHAR(200) NOT NULL,
    body VARCHAR(1000),
    data TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT now(),
    read_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_inbox_owner_created ON inbox_notifications (owner_email, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_inbox_owner_unread ON inbox_notifications (owner_email) WHERE read_at IS NULL;

CREATE TABLE IF NOT EXISTS notification_preferences (
    owner_email VARCHAR(255) PRIMARY KEY,
    -- comma separated event types the person has switched OFF per channel (everything is on by default)
    push_disabled TEXT NOT NULL DEFAULT '',
    inbox_disabled TEXT NOT NULL DEFAULT '',
    email_disabled TEXT NOT NULL DEFAULT '',
    quiet_start TIME,
    quiet_end TIME,
    -- comma separated staff ids: only these specialists' bookings notify this person; empty = all
    staff_filter TEXT NOT NULL DEFAULT '',
    stock_threshold INTEGER,
    updated_at TIMESTAMP NOT NULL DEFAULT now()
);
