-- Looks: a customer can like a look; stories: remember which salon stories a customer has seen.
CREATE TABLE IF NOT EXISTS look_likes (
    user_id    BIGINT    NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    look_id    BIGINT    NOT NULL REFERENCES looks (id) ON DELETE CASCADE,
    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, look_id)
);
CREATE INDEX IF NOT EXISTS idx_look_likes_look ON look_likes (look_id);

CREATE TABLE IF NOT EXISTS story_seen (
    user_id     BIGINT    NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    business_id BIGINT    NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    seen_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, business_id)
);
