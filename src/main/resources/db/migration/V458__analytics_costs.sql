-- Manual monthly cost table for the admin analytics (unit economics: CAC, payback). Written by a full admin only
-- (POST /api/admin/analytics/v2/costs, audited in admin_audit). Nothing reads it except the analytics endpoints.
CREATE TABLE IF NOT EXISTS analytics_costs (
    id         BIGSERIAL PRIMARY KEY,
    month      CHAR(7)       NOT NULL,
    kind       VARCHAR(16)   NOT NULL,
    amount     NUMERIC(12,2) NOT NULL,
    currency   CHAR(3)       NOT NULL DEFAULT 'AZN',
    note       VARCHAR(300),
    created_by VARCHAR(255)  NOT NULL,
    created_at TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_analytics_costs_month CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT chk_analytics_costs_kind CHECK (kind IN ('ads', 'outreach', 'tools', 'hosting', 'stores', 'other')),
    CONSTRAINT chk_analytics_costs_amount CHECK (amount >= 0)
);
CREATE INDEX IF NOT EXISTS idx_analytics_costs_month ON analytics_costs (month, kind);
