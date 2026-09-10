-- The customer's Stripe id, kept where it can be found before the first card exists.
--
-- The bug this fixes made saving a first card impossible for everybody:
--
--   1. beginSetup asks for the customer's Stripe id. The only place one was stored was
--      customer_payment_methods.stripe_customer_id, and that table is empty for somebody
--      who has never saved a card -- so a Stripe customer was created, used for the
--      SetupIntent, and then thrown away.
--   2. The card sheet attached the card to that customer.
--   3. confirmSetup asked again. The row still did not exist, because it is written at
--      the END of confirmSetup -- so a SECOND Stripe customer was created.
--   4. The ownership check compared the card's customer (the first) with the expected one
--      (the second), they differed, and the request was rejected with
--      "That card is not yours to save".
--
-- The id was only ever persisted as a side effect of saving a card, which is precisely
-- the thing it was needed for. It belongs on the user, where it exists from the first
-- time it is minted and does not depend on a card having been saved already.
ALTER TABLE users ADD COLUMN IF NOT EXISTS stripe_customer_id VARCHAR(255);

-- Two users sharing a Stripe customer would let one charge the other's saved cards.
-- Partial: the column is NULL for everybody who has never reached a payment screen.
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_stripe_customer
    ON users (stripe_customer_id) WHERE stripe_customer_id IS NOT NULL;

-- Backfill from the cards already saved, so anybody who got through this before keeps the
-- same Stripe customer instead of being handed a new one on their next card. DISTINCT ON
-- picks one deterministically for the rare account that already has two.
UPDATE users u
SET stripe_customer_id = c.stripe_customer_id
FROM (
    SELECT DISTINCT ON (user_id) user_id, stripe_customer_id
    FROM customer_payment_methods
    WHERE stripe_customer_id IS NOT NULL AND stripe_customer_id NOT LIKE 'mock-%'
    ORDER BY user_id, id
) c
WHERE c.user_id = u.id AND u.stripe_customer_id IS NULL;
