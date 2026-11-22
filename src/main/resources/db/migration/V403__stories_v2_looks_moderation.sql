-- Stories v2: salons post photo/video stories that expire after 24 h; customers' views are counted.
-- Looks: a salon may publish immediately (post-moderation); customers can report a look; admins can hide it.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS looks_auto_publish BOOLEAN NOT NULL DEFAULT false;

CREATE TABLE IF NOT EXISTS salon_stories (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    kind        VARCHAR(8)   NOT NULL,
    upload_id   UUID,
    video_name  VARCHAR(80),
    caption     VARCHAR(200),
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    expires_at  TIMESTAMP    NOT NULL,
    deleted_at  TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_salon_stories_public_id ON salon_stories (public_id);
CREATE INDEX IF NOT EXISTS idx_salon_stories_business ON salon_stories (business_id, expires_at);

CREATE TABLE IF NOT EXISTS salon_story_views (
    story_id BIGINT    NOT NULL REFERENCES salon_stories (id) ON DELETE CASCADE,
    user_id  BIGINT    NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    seen_at  TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (story_id, user_id)
);

CREATE TABLE IF NOT EXISTS look_reports (
    look_id     BIGINT       NOT NULL REFERENCES looks (id) ON DELETE CASCADE,
    user_id     BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    reason      VARCHAR(200),
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    resolved_at TIMESTAMP,
    PRIMARY KEY (look_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_look_reports_open ON look_reports (look_id) WHERE resolved_at IS NULL;
