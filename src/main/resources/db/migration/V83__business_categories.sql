-- Categories were two hardcoded arrays in the signup wizard and a free-text box on the
-- business profile. So one salon stored "hair-salons" (the wizard slugified its value),
-- another "Hair Salon", another "hair salon" — and the customer app, which groups salons
-- by this field, showed all three as separate categories.
--
-- One list, owned by the backend, so both apps offer the same options and store the same
-- string.
CREATE TABLE IF NOT EXISTS business_categories (
    id         BIGSERIAL PRIMARY KEY,
    slug       VARCHAR(64)  NOT NULL UNIQUE,
    name       VARCHAR(120) NOT NULL,
    sort_order INTEGER      NOT NULL DEFAULT 100,
    active     BOOLEAN      NOT NULL DEFAULT TRUE
);

INSERT INTO business_categories (slug, name, sort_order) VALUES
    ('hair-salon',        'Hair salon',         10),
    ('barbershop',        'Barbershop',         20),
    ('nail-salon',        'Nail salon',         30),
    ('brows-lashes',      'Brows & lashes',     40),
    ('skin-care',         'Skin care',          50),
    ('massage',           'Massage',            60),
    ('spa-wellness',      'Spa & wellness',     70),
    ('aesthetic-medicine','Aesthetic medicine', 80),
    ('hair-removal',      'Hair removal',       90),
    ('makeup',            'Make-up',           100),
    ('tattoo-piercing',   'Tattoo & piercing', 110),
    ('dental',            'Dental',            120),
    ('fitness',           'Fitness & yoga',    130),
    ('pet-grooming',      'Pet grooming',      140),
    ('other',             'Other',             999)
ON CONFLICT (slug) DO NOTHING;

-- Existing salons: match what they typed to the closest name so the directory does not
-- start out with a column of one-off spellings. Anything unmatched is left alone rather
-- than forced into "Other" — a real category somebody typed is better than a guess.
UPDATE businesses b
   SET category = c.name
  FROM business_categories c
 WHERE b.category IS NOT NULL
   AND lower(regexp_replace(b.category, '[^a-zA-Z]', '', 'g'))
     = lower(regexp_replace(c.name,     '[^a-zA-Z]', '', 'g'));

UPDATE businesses b
   SET category = c.name
  FROM business_categories c
 WHERE b.category IS NOT NULL
   AND lower(regexp_replace(b.category, '[^a-zA-Z]', '', 'g'))
     = lower(regexp_replace(c.slug,     '[^a-zA-Z]', '', 'g'));
