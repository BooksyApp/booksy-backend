-- customer-app: "not now" on the post-visit review prompt.
--
-- Without somewhere to record a dismissal the prompt would come back on every launch
-- until the customer gave in, which is how a reasonable ask turns into nagging. Stored
-- server-side rather than in the app so dismissing on one device holds on the next, and
-- kept out of `reviews` so a skip never lands in a salon's rating.
CREATE TABLE IF NOT EXISTS review_prompt_dismissals (
    appointment_id BIGINT PRIMARY KEY REFERENCES appointments (id) ON DELETE CASCADE,
    client_email   VARCHAR(255) NOT NULL,
    dismissed_at   TIMESTAMP    NOT NULL DEFAULT now()
);
