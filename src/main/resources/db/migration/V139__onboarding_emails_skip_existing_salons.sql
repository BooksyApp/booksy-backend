-- LR-16 rollout guard: the welcome email and the 72 h reminder are for salons that sign up
-- AFTER this feature ships. Every salon that already exists when this runs is marked as
-- having had both, so the sweep (which only picks rows where the column IS NULL) never
-- emails them — on staging now, and on prod at the deploy that brings V137 + V139 together.
UPDATE businesses
SET onboarding_welcome_sent_at  = COALESCE(onboarding_welcome_sent_at, NOW()),
    onboarding_reminder_sent_at = COALESCE(onboarding_reminder_sent_at, NOW());
