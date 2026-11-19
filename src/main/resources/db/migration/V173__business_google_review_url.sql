-- FG-W4-13: the salon's own Google review link. Offered to a customer after a 4 or 5 star review;
-- optional, and nothing is given for posting a review.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS google_review_url VARCHAR(500);
