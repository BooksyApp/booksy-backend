-- Back-office ops platform (2026-12-05): people notes + the alerts the founder gets within a minute.
-- people_notes: internal notes an admin leaves on an account (never shown to the user).
CREATE TABLE IF NOT EXISTS people_notes (
    id           BIGSERIAL PRIMARY KEY,
    user_id      BIGINT       NOT NULL,
    author_email VARCHAR(255) NOT NULL,
    note         VARCHAR(2000) NOT NULL,
    created_at   TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_people_notes_user ON people_notes (user_id, created_at DESC);

-- ops_alerts: one row per alert the engine raised (real traffic only). Purged after 30 days.
-- No message ever carries a password or a token.
CREATE TABLE IF NOT EXISTS ops_alerts (
    id             BIGSERIAL PRIMARY KEY,
    created_at     TIMESTAMP     NOT NULL DEFAULT now(),
    severity       VARCHAR(8)    NOT NULL,
    kind           VARCHAR(24)   NOT NULL,
    dedupe_key     VARCHAR(200)  NOT NULL,
    title          VARCHAR(200)  NOT NULL,
    detail         VARCHAR(500),
    link_path      VARCHAR(200),
    status         VARCHAR(8)    NOT NULL,
    channel_result VARCHAR(200)
);
CREATE INDEX IF NOT EXISTS idx_ops_alerts_created ON ops_alerts (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_ops_alerts_dedupe ON ops_alerts (dedupe_key, created_at DESC);
