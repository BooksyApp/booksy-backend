-- Image uploads (stored on the server's disk, see platform/storage) and the places that
-- show them: up to three photos on a review, and a salon's photo gallery.

CREATE TABLE IF NOT EXISTS uploads (
    id            UUID PRIMARY KEY,
    owner_user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    purpose       VARCHAR(32) NOT NULL,
    path          VARCHAR(255) NOT NULL,
    bytes         INTEGER NOT NULL,
    width         INTEGER,
    height        INTEGER,
    created_at    TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_uploads_owner ON uploads (owner_user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS review_photos (
    review_id  BIGINT NOT NULL REFERENCES reviews(id) ON DELETE CASCADE,
    upload_id  UUID   NOT NULL REFERENCES uploads(id) ON DELETE CASCADE,
    position   SMALLINT NOT NULL DEFAULT 0,
    PRIMARY KEY (review_id, upload_id)
);

CREATE TABLE IF NOT EXISTS business_photos (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL REFERENCES businesses(id) ON DELETE CASCADE,
    upload_id   UUID   NOT NULL REFERENCES uploads(id) ON DELETE CASCADE,
    position    INTEGER NOT NULL DEFAULT 0,
    created_at  TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE (business_id, upload_id)
);
CREATE INDEX IF NOT EXISTS idx_business_photos_business ON business_photos (business_id, position);
