-- LR-16: one welcome email after sign-up and one "you are not bookable yet" reminder 72 h
-- later. Each column is claimed once (UPDATE ... WHERE ... IS NULL), so a re-run or a second
-- app instance can never send either email twice.
ALTER TABLE businesses
    ADD COLUMN IF NOT EXISTS onboarding_welcome_sent_at TIMESTAMP,
    ADD COLUMN IF NOT EXISTS onboarding_reminder_sent_at TIMESTAMP;
