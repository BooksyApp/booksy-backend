-- App Store Guideline 1.2 (user-generated content): a customer can report anything another
-- party wrote (a salon's look, story or chat, another customer's review) and can block its
-- author. A block hides the author's content for that customer only and stops a blocked
-- salon from messaging them. Reports land in one queue the back office works through.

CREATE TABLE IF NOT EXISTS customer_blocks (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID        NOT NULL DEFAULT gen_random_uuid(),
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    -- SALON: target_id = businesses.id; USER: target_id = users.id (a review author)
    target_type VARCHAR(10) NOT NULL CHECK (target_type IN ('SALON', 'USER')),
    target_id   BIGINT      NOT NULL,
    created_at  TIMESTAMP   NOT NULL DEFAULT NOW(),
    CONSTRAINT ux_customer_blocks_pair UNIQUE (user_id, target_type, target_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_customer_blocks_public_id ON customer_blocks (public_id);

CREATE TABLE IF NOT EXISTS content_reports (
    id               BIGSERIAL PRIMARY KEY,
    public_id        UUID         NOT NULL DEFAULT gen_random_uuid(),
    reporter_user_id BIGINT       REFERENCES users (id) ON DELETE SET NULL,
    target_type      VARCHAR(16)  NOT NULL
        CHECK (target_type IN ('LOOK', 'STORY', 'REVIEW', 'CONVERSATION', 'SALON')),
    -- The target's public id, exactly as the app saw it.
    target_ref       VARCHAR(64)  NOT NULL,
    business_id      BIGINT       REFERENCES businesses (id) ON DELETE SET NULL,
    -- The customer who wrote a reported review (null for salon content).
    author_user_id   BIGINT       REFERENCES users (id) ON DELETE SET NULL,
    reason           VARCHAR(16)  NOT NULL CHECK (reason IN ('SPAM', 'ABUSE', 'NUDITY', 'FAKE', 'OTHER')),
    note             VARCHAR(500),
    status           VARCHAR(10)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    resolution       VARCHAR(500),
    resolved_by      VARCHAR(255),
    resolved_at      TIMESTAMP,
    created_at       TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_content_reports_public_id ON content_reports (public_id);
CREATE INDEX IF NOT EXISTS ix_content_reports_status ON content_reports (status, created_at DESC);
-- One open report per customer per thing; a second tap updates it instead of piling up.
CREATE UNIQUE INDEX IF NOT EXISTS ux_content_reports_open
    ON content_reports (reporter_user_id, target_type, target_ref) WHERE status = 'OPEN';
