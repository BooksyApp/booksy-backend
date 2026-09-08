-- The customer app coloured every card by hashing the salon's name, which is fine for
-- telling two cards apart and wrong for a card carrying a business's name: the salon had
-- no say in how its own card looked, and the palette was nothing to do with its branding.
ALTER TABLE loyalty_cards ADD COLUMN IF NOT EXISTS color_from VARCHAR(9);
ALTER TABLE loyalty_cards ADD COLUMN IF NOT EXISTS color_to   VARCHAR(9);
ALTER TABLE loyalty_cards ADD COLUMN IF NOT EXISTS icon       VARCHAR(32);
