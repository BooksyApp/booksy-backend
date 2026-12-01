-- Email one-time codes: proving an address at sign-up (SIGNUP_VERIFY) and the in-app
-- password reset (PASSWORD_RESET). Only an HMAC of the code is stored; a row whose
-- user_id is NULL is a "ghost" issued for an address with no matching account, so the
-- cooldown and hourly caps behave the same whether or not the address is registered.

CREATE TABLE IF NOT EXISTS email_otp_codes (
    id          BIGSERIAL PRIMARY KEY,
    email       VARCHAR(255) NOT NULL,
    user_id     BIGINT       REFERENCES users (id) ON DELETE CASCADE,
    purpose     VARCHAR(20)  NOT NULL CHECK (purpose IN ('SIGNUP_VERIFY', 'PASSWORD_RESET')),
    code_hash   VARCHAR(64)  NOT NULL,
    attempts    INT          NOT NULL DEFAULT 0,
    expires_at  TIMESTAMP    NOT NULL,
    consumed_at TIMESTAMP,
    request_ip  VARCHAR(64),
    created_at  TIMESTAMP    NOT NULL
);

CREATE INDEX IF NOT EXISTS ix_email_otp_codes_email ON email_otp_codes (email, purpose, created_at DESC);
CREATE INDEX IF NOT EXISTS ix_email_otp_codes_ip ON email_otp_codes (request_ip, created_at DESC);

-- Grandfathering: everyone who has an account before codes exist is treated as verified,
-- including the App Store review account. Only sign-ups from here on must prove the address.
UPDATE users SET email_verified = TRUE WHERE email_verified IS DISTINCT FROM TRUE;
