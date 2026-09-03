-- At-least-once delivery from Stripe means the same webhook event can arrive more
-- than once (and Stripe retries on any non-2xx). Record each processed event id so
-- the side effects (mark-PAID, etc.) run exactly once. (#61)
CREATE TABLE stripe_events (
    event_id     VARCHAR(255) PRIMARY KEY,
    event_type   VARCHAR(100),
    processed_at TIMESTAMP DEFAULT NOW()
);
