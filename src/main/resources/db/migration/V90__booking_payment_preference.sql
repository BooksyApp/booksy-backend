-- What the customer said they would pay with when they booked. The till still takes the
-- money — this is the salon knowing in advance that someone intends to use a gift card or
-- their points balance, instead of finding out at the counter.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS payment_preference VARCHAR(16);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS gift_card_code     VARCHAR(32);
