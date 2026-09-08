-- The stamp card was two columns on businesses: one card, no name, no end date, and no
-- list of what had been run before. A salon runs several over a year ("5 cuts by June",
-- "3 colours before Christmas"), so a card is a row, not a setting.
CREATE TABLE IF NOT EXISTS loyalty_cards (
    id                BIGSERIAL PRIMARY KEY,
    business_id       BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name              VARCHAR(255) NOT NULL,
    visits_required   INTEGER      NOT NULL,
    -- What they get. NULL means any service at the salon.
    reward_service_id BIGINT       REFERENCES services (id) ON DELETE SET NULL,
    -- The offer ends here. A card with no end date is one nobody hurries to fill.
    valid_until       DATE,
    active            BOOLEAN      NOT NULL DEFAULT true,
    created_at        TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT chk_loyalty_card_visits CHECK (visits_required > 0)
);
CREATE INDEX IF NOT EXISTS idx_loyalty_cards_business ON loyalty_cards (business_id, active);

CREATE TABLE IF NOT EXISTS client_loyalty_cards (
    id                BIGSERIAL PRIMARY KEY,
    card_id           BIGINT    NOT NULL REFERENCES loyalty_cards (id) ON DELETE CASCADE,
    client_id         BIGINT    NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    stamps            INTEGER   NOT NULL DEFAULT 0,
    rewards_available INTEGER   NOT NULL DEFAULT 0,
    rewards_used      INTEGER   NOT NULL DEFAULT 0,
    joined_at         TIMESTAMP NOT NULL DEFAULT now(),

    CONSTRAINT chk_client_card_counts CHECK (stamps >= 0 AND rewards_available >= 0)
);
-- One card per client per campaign: a second row would double-count their visits.
CREATE UNIQUE INDEX IF NOT EXISTS uq_client_loyalty_card ON client_loyalty_cards (card_id, client_id);
CREATE INDEX IF NOT EXISTS idx_client_loyalty_cards_client ON client_loyalty_cards (client_id);
