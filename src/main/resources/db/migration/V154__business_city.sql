-- Search panel (founder-approved 2026-11-17): "HARADA" lists the cities of live salons. There was
-- no city column — only the free-text address ("Nizami küç. 45, Bakı, Azerbaijan"). The city is
-- now a STORED GENERATED column computed from the address by an immutable function, so every
-- salon — new or edited, through any code path (hub, admin, seed) — gets its city with no app
-- change and no trigger. district is a plain nullable column for later geocoded data (P2).
--
-- Rule: split the address on commas; drop a trailing country name; the last remaining part is
-- the city when there are at least two parts (street + city) and it carries no digits after a
-- leading postal code is stripped ("AZ1000 Bakı" -> "Bakı"). Otherwise NULL (unknown city).
CREATE OR REPLACE FUNCTION booqi_city_of(addr text) RETURNS text
    LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    WITH p AS (
        SELECT array_remove(ARRAY(SELECT btrim(x) FROM unnest(string_to_array(COALESCE(addr, ''), ',')) AS x), '') AS a
    ), q AS (
        SELECT CASE
                   WHEN cardinality(a) >= 2 AND lower(a[cardinality(a)]) IN
                        ('azerbaijan', 'azərbaycan', 'azerbaycan', 'азербайджан', 'poland', 'polska', 'польша', 'polşa')
                   THEN a[1:cardinality(a) - 1]
                   ELSE a
               END AS a
        FROM p
    ), c AS (
        SELECT CASE WHEN cardinality(a) >= 2
                    THEN btrim(regexp_replace(a[cardinality(a)], '^[A-Za-z]{0,3}[- ]?[0-9]{2,6}(-[0-9]{2,4})?\s+', ''))
               END AS city
        FROM q
    )
    SELECT CASE WHEN city IS NULL OR city = '' OR city ~ '[0-9]' THEN NULL ELSE city END FROM c
$$;

ALTER TABLE businesses ADD COLUMN IF NOT EXISTS city text GENERATED ALWAYS AS (booqi_city_of(address)) STORED;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS district text;
CREATE INDEX IF NOT EXISTS ix_businesses_city_lower ON businesses (lower(city));
