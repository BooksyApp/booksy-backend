-- #304: a client's saved / favourite businesses (keyed by the JWT email, since a
-- first-class client record is per-business and may not exist yet).
CREATE TABLE client_favorites (
    id          BIGSERIAL PRIMARY KEY,
    user_email  VARCHAR(255) NOT NULL,
    business_id BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    created_at  TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE (user_email, business_id)
);
CREATE INDEX idx_client_favorites_email ON client_favorites (user_email);

-- #233 / #298: identify a client within a business by email (case-insensitive) or
-- phone, so booking history can be attributed to one client record.
CREATE UNIQUE INDEX IF NOT EXISTS uq_clients_business_email
    ON clients (business_id, lower(email))
    WHERE email IS NOT NULL AND status <> 'DELETED';
CREATE INDEX IF NOT EXISTS idx_clients_business_phone ON clients (business_id, phone);
