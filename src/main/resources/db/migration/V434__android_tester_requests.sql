-- Android closed test: people ask to be let in (staff invite, owner, other). AUTO mode (app.android_optin_url set)
-- mails the opt-in link straight away and stores ADDED; QUEUE mode keeps PENDING until the admin adds the email in Play Console.
CREATE TABLE IF NOT EXISTS android_tester_requests (
    id           BIGSERIAL PRIMARY KEY,
    email        VARCHAR(320) NOT NULL,
    name         VARCHAR(200),
    source       VARCHAR(20)  NOT NULL,
    business_id  BIGINT,
    status       VARCHAR(10)  NOT NULL DEFAULT 'PENDING',
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    added_at     TIMESTAMPTZ,
    last_sent_at TIMESTAMPTZ,
    CONSTRAINT chk_android_tester_source CHECK (source IN ('STAFF_INVITE', 'OWNER', 'OTHER')),
    CONSTRAINT chk_android_tester_status CHECK (status IN ('PENDING', 'ADDED'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_android_tester_email ON android_tester_requests (lower(email));
CREATE INDEX IF NOT EXISTS idx_android_tester_status ON android_tester_requests (status, created_at DESC);

INSERT INTO platform_settings (key, value) VALUES ('app.android_optin_url', '')
ON CONFLICT (key) DO NOTHING;
