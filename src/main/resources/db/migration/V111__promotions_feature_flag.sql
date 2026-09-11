-- Promotion becomes a feature flag instead of a setting of its own.
--
-- V109 gave it `promotions.enabled` in platform_settings: one boolean, on or off for the
-- whole platform. Feature flags already exist (V97) and already do this better — they
-- resolve business, then country, then global — so promotion can be opened to one salon,
-- or one market, without being open to everybody.
--
-- It also puts the switch where every other switch is. A setting called
-- `promotions.enabled` living three screens from the only page that shows promotions is
-- how a feature ships off with nothing obvious to turn it on.
INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled, description)
VALUES ('promotions', 'global', '*', false,
        'Salons can buy promoted placement from their own panel.')
ON CONFLICT DO NOTHING;

-- Carry over whatever the setting was saying, so turning this on is not undone by the
-- migration that replaced it.
UPDATE feature_flags f
SET enabled = true
WHERE f.flag_key = 'promotions' AND f.scope_type = 'global'
  AND EXISTS (
      SELECT 1 FROM platform_settings s
      WHERE s.key = 'promotions.enabled' AND lower(s.value) = 'true');

-- No reader left. Removed rather than left behind: a stale switch is one somebody
-- eventually flips expecting it to do something.
DELETE FROM platform_settings WHERE key = 'promotions.enabled';
