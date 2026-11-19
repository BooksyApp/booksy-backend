-- FG-W5-06: the salon's planned revenue per month, one row per salon per month (month = its
-- first day). The analytics revenue report sets it against what the month actually brought in.

CREATE TABLE revenue_plans (
    business_id BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    month       DATE           NOT NULL,
    amount      NUMERIC(12, 2) NOT NULL CHECK (amount >= 0),
    updated_at  TIMESTAMP      NOT NULL DEFAULT NOW(),
    PRIMARY KEY (business_id, month)
);
