-- "Packages / memberships" were one table (V24): a prepaid block of sessions that runs
-- out. That is not a membership. A membership renews, costs the same every period, and
-- pays for itself through a standing benefit — a discount, or sessions that refill. The
-- customer app had a Membership section with nothing behind it because the concept did
-- not exist.

CREATE TABLE IF NOT EXISTS memberships (
    id                    BIGSERIAL PRIMARY KEY,
    business_id           BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name                  VARCHAR(255)  NOT NULL,
    description           VARCHAR(500),
    price                 NUMERIC(10,2) NOT NULL,
    -- Billed every N months. 1 is monthly, 12 annual; anything else is the salon's call.
    billing_period_months INTEGER       NOT NULL DEFAULT 1,
    -- What the member gets. Either or both: a standing discount on every visit, and a
    -- number of sessions that refills each period.
    discount_percent      INTEGER       NOT NULL DEFAULT 0,
    included_sessions     INTEGER       NOT NULL DEFAULT 0,
    service_id            BIGINT        REFERENCES services (id) ON DELETE SET NULL,
    active                BOOLEAN       NOT NULL DEFAULT true,
    created_at            TIMESTAMP     NOT NULL DEFAULT now(),

    CONSTRAINT chk_membership_price    CHECK (price >= 0),
    CONSTRAINT chk_membership_period   CHECK (billing_period_months > 0),
    CONSTRAINT chk_membership_discount CHECK (discount_percent BETWEEN 0 AND 100)
);
CREATE INDEX IF NOT EXISTS idx_memberships_business ON memberships (business_id, active);

CREATE TABLE IF NOT EXISTS client_memberships (
    id                 BIGSERIAL PRIMARY KEY,
    client_id          BIGINT       NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    membership_id      BIGINT       NOT NULL REFERENCES memberships (id) ON DELETE CASCADE,
    status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    started_at         TIMESTAMP    NOT NULL DEFAULT now(),
    -- When the next payment is due. Also the date the included sessions refill.
    renews_at          TIMESTAMP    NOT NULL,
    -- NULL until the member cancels; the membership stays usable until renews_at.
    cancelled_at       TIMESTAMP,
    sessions_remaining INTEGER      NOT NULL DEFAULT 0,

    CONSTRAINT chk_client_membership_status CHECK (status IN ('ACTIVE','CANCELLING','EXPIRED')),
    CONSTRAINT chk_client_membership_sessions CHECK (sessions_remaining >= 0)
);
-- One live membership of a given kind per client: a second row would double-bill.
CREATE UNIQUE INDEX IF NOT EXISTS uq_client_membership_live
    ON client_memberships (client_id, membership_id) WHERE status <> 'EXPIRED';
CREATE INDEX IF NOT EXISTS idx_client_memberships_client ON client_memberships (client_id, status);
