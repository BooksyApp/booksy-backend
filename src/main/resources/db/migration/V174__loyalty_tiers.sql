-- FG-W4-07: salon levels from the lifetime points a client has earned there. A level adds its
-- bonus to every purchase-earned point from then on. Lifetime points are kept on the account
-- (not summed each time) so spending points never drops a client a level.
CREATE TABLE IF NOT EXISTS loyalty_tiers (
    id            BIGSERIAL PRIMARY KEY,
    business_id   BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name          VARCHAR(40) NOT NULL,
    min_points    BIGINT      NOT NULL,
    bonus_percent INTEGER     NOT NULL DEFAULT 0,
    CONSTRAINT chk_loyalty_tier_min   CHECK (min_points >= 0),
    CONSTRAINT chk_loyalty_tier_bonus CHECK (bonus_percent BETWEEN 0 AND 100),
    CONSTRAINT ux_loyalty_tier_threshold UNIQUE (business_id, min_points)
);

ALTER TABLE loyalty_accounts ADD COLUMN IF NOT EXISTS lifetime_points BIGINT NOT NULL DEFAULT 0;

-- Start from what each client has already earned from purchases, not from zero.
UPDATE loyalty_accounts a SET lifetime_points = COALESCE(
    (SELECT SUM(l.delta) FROM loyalty_ledger l
      WHERE l.account_id = a.id AND l.delta > 0 AND l.reason = 'EARN_SALE'), 0);
