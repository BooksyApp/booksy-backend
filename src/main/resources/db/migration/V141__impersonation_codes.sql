-- A-01: "Open as owner" from the ops admin. The admin lives on another origin than the hub,
-- so the session cannot be handed over through localStorage. The admin gets a one-time code
-- (≤ 60 s, single use) that the hub exchanges for a session. Only the SHA-256 of the code is
-- stored, so a database read cannot replay one.
CREATE TABLE IF NOT EXISTS impersonation_codes (
    id          BIGSERIAL PRIMARY KEY,
    code_hash   VARCHAR(64)  NOT NULL UNIQUE,
    user_id     BIGINT       NOT NULL,
    business_id BIGINT,
    actor       VARCHAR(255) NOT NULL,
    reason      TEXT         NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ  NOT NULL,
    used_at     TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_impersonation_codes_expires ON impersonation_codes (expires_at);
