-- customer-app: a customer had nowhere to enter a promo code. Codes were created in
-- the manager app (#28) and PromoApi could price them, but nothing carried a code from
-- the person using it to the till that charges them. The code rides on the appointment
-- so the salon sees it at checkout and the payment applies it (#303).
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS promo_code VARCHAR(40);
