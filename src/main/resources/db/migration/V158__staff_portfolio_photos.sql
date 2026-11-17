-- FG-W2-29 (B-26): a specialist's "Works" gallery — customers pick a master by photos of
-- their work. The image is an ordinary public upload (purpose STAFF_PORTFOLIO, served from
-- /api/public/uploads/<upload_id>.jpg); this row ties it to a staff member of one salon.
-- public_id from the start (V147 convention): only it ever leaves the server.
CREATE TABLE IF NOT EXISTS staff_portfolio_photos (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id    BIGINT       NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    upload_id   UUID         NOT NULL REFERENCES uploads (id) ON DELETE CASCADE,
    caption     VARCHAR(200),
    service_id  BIGINT       REFERENCES services (id) ON DELETE SET NULL,
    position    INTEGER      NOT NULL DEFAULT 0,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    UNIQUE (staff_id, upload_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_staff_portfolio_photos_public_id ON staff_portfolio_photos (public_id);
CREATE INDEX IF NOT EXISTS idx_staff_portfolio_photos_staff ON staff_portfolio_photos (staff_id, position);
CREATE INDEX IF NOT EXISTS idx_staff_portfolio_photos_business ON staff_portfolio_photos (business_id);
