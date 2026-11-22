-- Customer profile photo (an AVATAR upload) and per-type, per-channel notification choices.
ALTER TABLE users ADD COLUMN IF NOT EXISTS photo_url VARCHAR(255);

-- Opt-OUT rows only matter: no row means "on". Keyed by the account email (the JWT subject).
CREATE TABLE IF NOT EXISTS customer_notification_prefs (
    email      VARCHAR(255) NOT NULL,
    type       VARCHAR(24)  NOT NULL,
    channel    VARCHAR(8)   NOT NULL,
    enabled    BOOLEAN      NOT NULL,
    updated_at TIMESTAMP    NOT NULL DEFAULT NOW(),
    PRIMARY KEY (email, type, channel)
);
