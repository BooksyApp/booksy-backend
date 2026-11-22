-- Looks / works: a salon's own photos of finished work, tagged with the service and the
-- specialist. Public only once the platform has approved them (status APPROVED).
CREATE TABLE IF NOT EXISTS looks (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    upload_id   UUID         NOT NULL REFERENCES uploads (id) ON DELETE CASCADE,
    title       VARCHAR(120),
    service_id  BIGINT       REFERENCES services (id) ON DELETE SET NULL,
    staff_id    BIGINT       REFERENCES staff (id) ON DELETE SET NULL,
    price_from  NUMERIC(10, 2),
    tags        VARCHAR(200),
    status      VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    reject_note VARCHAR(200),
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    reviewed_at TIMESTAMP,
    reviewed_by VARCHAR(255),
    UNIQUE (upload_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_looks_public_id ON looks (public_id);
CREATE INDEX IF NOT EXISTS idx_looks_business ON looks (business_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_looks_status ON looks (status, created_at DESC);

CREATE TABLE IF NOT EXISTS saved_looks (
    user_id    BIGINT    NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    look_id    BIGINT    NOT NULL REFERENCES looks (id) ON DELETE CASCADE,
    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, look_id)
);
CREATE INDEX IF NOT EXISTS idx_saved_looks_look ON saved_looks (look_id);
