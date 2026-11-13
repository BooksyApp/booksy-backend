-- A salon's currency comes from its country (V93), and from now on its country comes from
-- where the owner put it (BusinessCountryResolver). Salons created before that have no
-- country and still carry V17's 'USD' default, so a Polish salon priced in złoty showed
-- "$" in the manager app.
--
-- Backfill: a salon with no country, still on the untouched 'USD' default, whose address
-- names a supported country, gets that country and its currency. A currency anyone set by
-- hand (anything but 'USD') is left alone, and so is every salon whose address names no
-- country — those are for the admin app, not a guess.
WITH names (code, name) AS (
    SELECT code, name FROM supported_countries
    UNION ALL VALUES
        ('PL', 'Polska'),
        ('DE', 'Deutschland'),
        ('ES', 'España'),
        ('AZ', 'Azərbaycan'),
        ('GB', 'UK')
),
matched AS (
    SELECT DISTINCT ON (b.id) b.id, sc.code, sc.currency
    FROM businesses b
    JOIN names n ON b.address ~* ('(^|,)\s*' || n.name || '\s*$')
    JOIN supported_countries sc ON sc.code = n.code
    WHERE b.country_code IS NULL
      AND b.currency = 'USD'
    ORDER BY b.id, length(n.name) DESC
)
UPDATE businesses b
SET country_code = m.code,
    currency     = m.currency
FROM matched m
WHERE b.id = m.id;

-- The clock follows the country too. Every salon got 'Europe/Warsaw' by default, so one
-- outside Poland computed its free slots and no-show sweep hours off. Only rows still on
-- that default are moved; a zone someone chose stays.
UPDATE businesses b
SET timezone = sc.default_timezone
FROM supported_countries sc
WHERE b.country_code = sc.code
  AND sc.default_timezone IS NOT NULL
  AND b.timezone = 'Europe/Warsaw'
  AND sc.default_timezone <> 'Europe/Warsaw';

-- A salon that already has a country but never had its currency follow it.
UPDATE businesses b
SET currency = sc.currency
FROM supported_countries sc
WHERE b.country_code = sc.code
  AND b.currency = 'USD'
  AND sc.currency <> 'USD';

-- Until the owner sets a location, a new salon's prices need some currency; booqi launches
-- in Poland. The country stays null — that is the resolver's to fill in, not a default's.
ALTER TABLE businesses ALTER COLUMN currency SET DEFAULT 'PLN';
