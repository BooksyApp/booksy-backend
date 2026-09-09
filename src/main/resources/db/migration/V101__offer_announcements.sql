-- An offer that nobody is told about only reaches people already scrolling the app.
--
-- The point of a cut price is to bring somebody back who was not thinking about booking,
-- and the only channel this product has for that is a push to the people who already know
-- the salon: its past clients and the customers who saved it.
--
-- One column, not a table, because the only thing that has to be remembered is when the
-- salon last sent one — a salon editing twenty services one at a time must not send twenty
-- pushes, and a salon that runs a sale every week must not become the reason somebody
-- turns notifications off.

ALTER TABLE businesses ADD COLUMN IF NOT EXISTS offer_notified_at TIMESTAMP;
