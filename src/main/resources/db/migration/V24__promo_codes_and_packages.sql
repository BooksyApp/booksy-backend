-- #303: promo / discount codes, scoped to a business.
CREATE TABLE promo_codes (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    code        VARCHAR(40) NOT NULL,
    type        VARCHAR(10) NOT NULL,          -- PERCENT | FIXED
    value       NUMERIC(10, 2) NOT NULL,
    max_uses    INTEGER,                       -- NULL = unlimited
    uses        INTEGER NOT NULL DEFAULT 0,
    valid_from  TIMESTAMP,
    valid_to    TIMESTAMP,
    active      BOOLEAN NOT NULL DEFAULT true,
    created_at  TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE (business_id, code),
    CONSTRAINT chk_promo_type  CHECK (type IN ('PERCENT', 'FIXED')),
    CONSTRAINT chk_promo_value CHECK (value >= 0 AND (type <> 'PERCENT' OR value <= 100))
);

-- #301: prepaid session bundles (packages / memberships) and a client's remaining sessions.
CREATE TABLE service_packages (
    id             BIGSERIAL PRIMARY KEY,
    business_id    BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name           VARCHAR(255) NOT NULL,
    service_id     BIGINT REFERENCES services (id) ON DELETE SET NULL,
    sessions_total INTEGER NOT NULL,
    price          NUMERIC(10, 2) NOT NULL,
    active         BOOLEAN NOT NULL DEFAULT true,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_pkg_sessions CHECK (sessions_total > 0),
    CONSTRAINT chk_pkg_price    CHECK (price >= 0)
);

CREATE TABLE client_packages (
    id                 BIGSERIAL PRIMARY KEY,
    client_id          BIGINT NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    package_id         BIGINT NOT NULL REFERENCES service_packages (id) ON DELETE CASCADE,
    sessions_remaining INTEGER NOT NULL,
    purchased_at       TIMESTAMP NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_client_pkg_remaining CHECK (sessions_remaining >= 0)
);
CREATE INDEX idx_client_packages_client ON client_packages (client_id);
