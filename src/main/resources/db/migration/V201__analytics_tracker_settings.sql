-- FG-B-01: Meta Pixel / Google Analytics ids, entered by ops in the admin. Blank = the public
-- site loads nothing; with an id it loads the tracker only after the visitor accepts cookies.
INSERT INTO platform_settings (key, value) VALUES
    ('analytics.meta_pixel_id',     ''),
    ('analytics.ga_measurement_id', '')
ON CONFLICT (key) DO NOTHING;
