-- Things the platform decides for the apps, rather than each app shipping its own copy.
--
-- Maintenance, the minimum app version, a banner: all of them were previously changed by
-- releasing a new build, which is exactly the wrong tool for "the payment provider is
-- down for the next hour".
CREATE TABLE IF NOT EXISTS platform_settings (
    key        VARCHAR(64) PRIMARY KEY,
    value      VARCHAR(500),
    updated_at TIMESTAMP NOT NULL DEFAULT now(),
    updated_by VARCHAR(255)
);

INSERT INTO platform_settings (key, value) VALUES
    ('app.maintenance',        'false'),
    ('app.maintenance_message', ''),
    ('app.min_version',        ''),
    ('web.maintenance',        'false'),
    ('web.maintenance_message', ''),
    ('announcement',           ''),
    ('signups.customers_open', 'true'),
    ('signups.businesses_open', 'true'),
    -- Where a map opens when it has no better idea. A hard-coded point in Krakow was in
    -- four files at once, which is how three of them ended up pointing somewhere else.
    ('map.default_lat',        '50.0614'),
    ('map.default_lng',        '19.9366'),
    ('map.default_zoom',       '12')
ON CONFLICT (key) DO NOTHING;

-- A country's bounding box, so a map opens on the country a salon is actually in rather
-- than on whatever the app was compiled with.
ALTER TABLE supported_countries ADD COLUMN IF NOT EXISTS center_lat NUMERIC(9,6);
ALTER TABLE supported_countries ADD COLUMN IF NOT EXISTS center_lng NUMERIC(9,6);
ALTER TABLE supported_countries ADD COLUMN IF NOT EXISTS default_zoom INTEGER;

UPDATE supported_countries SET center_lat = 52.2297, center_lng = 21.0122, default_zoom = 6 WHERE code = 'PL' AND center_lat IS NULL;
UPDATE supported_countries SET center_lat = 51.5072, center_lng = -0.1276, default_zoom = 6 WHERE code = 'GB' AND center_lat IS NULL;
UPDATE supported_countries SET center_lat = 52.5200, center_lng = 13.4050, default_zoom = 6 WHERE code = 'DE' AND center_lat IS NULL;
UPDATE supported_countries SET center_lat = 40.4168, center_lng = -3.7038, default_zoom = 6 WHERE code = 'ES' AND center_lat IS NULL;
UPDATE supported_countries SET center_lat = 40.4093, center_lng = 49.8671, default_zoom = 7 WHERE code = 'AZ' AND center_lat IS NULL;
