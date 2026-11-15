-- v1 pricing, edited from the ops admin instead of shipped in three code bases.
-- One row: the whole config as JSON (launch banner, free-during-launch flag, plan cards).
-- platform_settings.value is VARCHAR(500) and cannot hold it.
CREATE TABLE IF NOT EXISTS pricing_config (
    id         SMALLINT PRIMARY KEY CHECK (id = 1),
    config     TEXT NOT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT now(),
    updated_by VARCHAR(255)
);

INSERT INTO pricing_config (id, config) VALUES (1,
 '{"isFreeDuringLaunch":true,"launchBanner":{"az":"Launch dövründə pulsuz","en":"Free during launch","ru":"Бесплатно в период запуска","pl":"Za darmo w okresie startu"},"plans":[]}')
ON CONFLICT (id) DO NOTHING;

-- "İlk 100" cohort visibility (home section + badge). Flag only for now: the web reads it
-- from /api/public/platform -> flags.ilk100_home; no UI section is built yet.
INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled, description)
VALUES ('ilk100_home', 'global', '*', false,
        'Show the "İlk 100" cohort section/badge on the home page.')
ON CONFLICT DO NOTHING;
