-- "First 20 salons" interest form: a public lead inbox for the booqi team (follow-up by email).
CREATE TABLE IF NOT EXISTS salon_leads (
    id                BIGSERIAL PRIMARY KEY,
    public_id         UUID          NOT NULL DEFAULT gen_random_uuid(),
    salon_name        VARCHAR(120)  NOT NULL,
    contact_name      VARCHAR(100)  NOT NULL,
    phone             VARCHAR(20)   NOT NULL,
    email             VARCHAR(254)  NOT NULL,
    address           VARCHAR(200)  NOT NULL,
    instagram         VARCHAR(120),
    preferred_time    VARCHAR(12),
    message           VARCHAR(1000),
    source            VARCHAR(64),
    locale            VARCHAR(2)    NOT NULL DEFAULT 'az',
    status            VARCHAR(20)   NOT NULL DEFAULT 'NEW',
    admin_notes       TEXT,
    assigned_to       VARCHAR(254),
    client_platform   VARCHAR(20),
    ip_hash           VARCHAR(64),
    created_at        TIMESTAMP     NOT NULL DEFAULT NOW(),
    last_submitted_at TIMESTAMP     NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_salon_leads_status CHECK (status IN ('NEW','CONTACTED','DEMO_SCHEDULED','ACTIVE','DECLINED'))
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_salon_leads_public_id ON salon_leads (public_id);
CREATE UNIQUE INDEX IF NOT EXISTS ux_salon_leads_email ON salon_leads (LOWER(email));
CREATE INDEX IF NOT EXISTS idx_salon_leads_status ON salon_leads (status);
CREATE INDEX IF NOT EXISTS idx_salon_leads_created ON salon_leads (created_at DESC);
