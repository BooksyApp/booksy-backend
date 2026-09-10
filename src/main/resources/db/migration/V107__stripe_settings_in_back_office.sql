-- Stripe's keys, moved from the deploy host into the back office.
--
-- They lived only in deploy/.env, which meant switching payments on required SSH to the
-- production box. Nobody who runs this business has that, so "payments are off" was a
-- state only a developer could leave -- and the admin panel could not even see it: its
-- Integrations page counts Stripe events and says nothing about whether Stripe is
-- configured at all.
--
-- The environment variables still work and are still read. What changes is that they are
-- no longer the only way in.
--
-- On precedence: a value set here WINS over the environment variable. That is the
-- uncomfortable direction, and it is the deliberate one -- the opposite ordering produces
-- a panel where an admin types a key, saves, sees it stored, and nothing happens, which
-- is worse than the risk it avoids. An environment variable is now the fallback for a
-- deployment that has not been configured through the panel.
--
-- On secrets: stripe.secret_key and stripe.webhook_secret can move money and can forge
-- webhooks respectively. They are never returned by any read API -- PlatformAdminService
-- masks them to a last-four hint -- so they can be written here and never read back out.
-- Anyone with the platform-admin role can still replace them, which is a real widening of
-- what that role can do, accepted so that the business can turn its own payments on.
INSERT INTO platform_settings (key, value) VALUES
    -- The master switch. Off until a key is actually present, so an enabled flag with no
    -- key reads as off rather than failing on the first charge.
    ('stripe.enabled',         'false'),
    -- Public by design: it names the account and can create nothing but tokens against it.
    -- The apps fetch it from /api/public/platform.
    ('stripe.publishable_key', ''),
    -- Write-only from here on.
    ('stripe.secret_key',      ''),
    ('stripe.webhook_secret',  '')
ON CONFLICT (key) DO NOTHING;
