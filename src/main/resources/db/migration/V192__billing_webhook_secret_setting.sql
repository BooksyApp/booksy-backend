-- The billing (subscriptions) webhook endpoint has its own Stripe signing secret, distinct from
-- the payments endpoint's (stripe.webhook_secret). Stored write-only like the other secrets;
-- SubscriptionWebhookService reads it first and falls back to stripe.billing.webhook-secret.
INSERT INTO platform_settings (key, value) VALUES ('stripe.billing_webhook_secret', '')
ON CONFLICT (key) DO NOTHING;
