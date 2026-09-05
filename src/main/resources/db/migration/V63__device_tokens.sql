-- #305: no push notification infrastructure existed — no device-token model, no
-- push provider, and NotificationService/NotificationResult only ever produced an
-- email channel. This adds the device-token registry a mobile client registers
-- against; PushNotificationSender (added alongside this migration) is the pluggable
-- provider that reads it.
CREATE TABLE device_tokens (
    id BIGSERIAL PRIMARY KEY,
    -- Matches users.email / Authentication#getName() — the same identity already
    -- used to key notification_log.recipient_email, so a booking event's
    -- clientEmail joins straight to this table with no separate customer-id concept.
    owner_email VARCHAR(255) NOT NULL,
    platform VARCHAR(20) NOT NULL,
    token VARCHAR(500) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT now(),
    last_seen_at TIMESTAMP NOT NULL DEFAULT now(),
    CONSTRAINT uq_device_tokens_owner_token UNIQUE (owner_email, token)
);

CREATE INDEX idx_device_tokens_owner_active ON device_tokens (owner_email, active);
