-- Integration marketplace: per-salon settings for the integrations that need any (own-page tracking
-- ids). The global on/off switches live in platform_settings as integration.<key>.enabled.
CREATE TABLE IF NOT EXISTS business_integrations (
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    key         VARCHAR(40)  NOT NULL,
    config      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (business_id, key)
);

-- Data feeds (Power BI / Google Sheets): sales get a public id like the other feed entities, so no
-- row number ever leaves the API.
ALTER TABLE sales ADD COLUMN IF NOT EXISTS public_id UUID NOT NULL DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX IF NOT EXISTS uq_sales_public_id ON sales (public_id);
-- "updated_since" paging walks these in order.
CREATE INDEX IF NOT EXISTS idx_appointments_biz_updated ON appointments (business_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_sales_biz_updated ON sales (business_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_clients_biz_updated ON clients (business_id, updated_at);
