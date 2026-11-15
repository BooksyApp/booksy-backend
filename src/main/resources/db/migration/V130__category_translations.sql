-- Business categories in four languages.
--
-- `name` stays the English name and the stored key (businesses.category holds it, the web
-- filters by it), so every existing client keeps working. The per-locale columns carry what
-- people actually read; a blank one falls back to `name` in the API.
ALTER TABLE business_categories ADD COLUMN IF NOT EXISTS name_az VARCHAR(120);
ALTER TABLE business_categories ADD COLUMN IF NOT EXISTS name_ru VARCHAR(120);
ALTER TABLE business_categories ADD COLUMN IF NOT EXISTS name_pl VARCHAR(120);

UPDATE business_categories c SET name_az = v.az, name_ru = v.ru, name_pl = v.pl
  FROM (VALUES
    ('hair-salon',         'Gözəllik salonu',   'Салон красоты',          'Salon urody'),
    ('barbershop',         'Bərbərxana',        'Барбершоп',              'Barber shop'),
    ('nail-salon',         'Dırnaq studiyası',  'Ногтевая студия',        'Studio paznokci'),
    ('brows-lashes',       'Qaş və kirpik',     'Брови и ресницы',        'Brwi i rzęsy'),
    ('skin-care',          'Kosmetologiya',     'Косметология',           'Kosmetologia'),
    ('massage',            'Masaj',             'Массаж',                 'Masaż'),
    ('spa-wellness',       'Spa və sağlamlıq',  'СПА и велнес',           'Spa i wellness'),
    ('aesthetic-medicine', 'Estetik tibb',      'Эстетическая медицина',  'Medycyna estetyczna'),
    ('hair-removal',       'Epilyasiya',        'Эпиляция',               'Depilacja'),
    ('makeup',             'Makiyaj',           'Макияж',                 'Makijaż'),
    ('tattoo-piercing',    'Tatu və pirsinq',   'Тату и пирсинг',         'Tatuaż i piercing'),
    ('dental',             'Stomatologiya',     'Стоматология',           'Stomatologia'),
    ('fitness',            'Fitnes və yoqa',    'Фитнес и йога',          'Fitness i joga'),
    ('pet-grooming',       'Heyvan baxımı',     'Груминг животных',       'Pielęgnacja zwierząt'),
    ('other',              'Digər',             'Другое',                 'Inne')
  ) AS v(slug, az, ru, pl)
 WHERE c.slug = v.slug AND c.name_az IS NULL;
