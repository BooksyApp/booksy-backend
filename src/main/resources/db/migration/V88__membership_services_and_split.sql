-- A membership covers a set of services, not one. `memberships.service_id` could name a
-- single service, so "unlimited blow-dry and treatments" was not expressible and the till
-- had nothing to check a booking against.
CREATE TABLE IF NOT EXISTS membership_services (
    membership_id BIGINT NOT NULL REFERENCES memberships (id) ON DELETE CASCADE,
    service_id    BIGINT NOT NULL REFERENCES services (id)    ON DELETE CASCADE,
    PRIMARY KEY (membership_id, service_id)
);

-- Carry the old single-service plans over so nothing loses its coverage.
INSERT INTO membership_services (membership_id, service_id)
SELECT id, service_id FROM memberships WHERE service_id IS NOT NULL
ON CONFLICT DO NOTHING;

-- A gift card rarely covers the whole bill. The split columns only knew cash and card, so
-- a customer with 20 left on a card and 80 to pay had to be rung up as two sales or have
-- the card ignored.
ALTER TABLE sales ADD COLUMN IF NOT EXISTS gift_card_amount NUMERIC(10, 2);
ALTER TABLE sales ADD COLUMN IF NOT EXISTS gift_card_code   VARCHAR(32);

-- Selling a membership or a gift card at the till is a sale line like any other; these
-- say what the line actually was, so the sale can enrol the client or issue the card.
ALTER TABLE sale_items ADD COLUMN IF NOT EXISTS membership_id BIGINT;
ALTER TABLE sale_items ADD COLUMN IF NOT EXISTS gift_card_amount NUMERIC(10, 2);
