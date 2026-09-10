-- The customer app's dark theme, switchable from the back office.
--
-- On by default. The flag exists to turn the feature off if it turns out wrong on a real
-- phone — a salon photograph that only reads on white, a screen nobody checked — not to
-- gate a rollout. An app that cannot reach the flag endpoint keeps the theme it shipped
-- with, which is the same answer.
--
-- Reaching a phone takes one relaunch: the palette is settled before the first screen is
-- imported, so a flag arriving over the network decides the launch after the one that
-- received it. That is a property of how the theme is built, not of this row.
INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled, description) VALUES
    ('dark_mode', 'global', '*', true, 'Dark theme in the customer app, following the phone')
ON CONFLICT (flag_key, scope_type, scope_id) DO NOTHING;
