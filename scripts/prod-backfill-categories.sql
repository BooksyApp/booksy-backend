-- ============================================================================
-- PRODUCTION BACKFILL: give every salon without a category a best-guess one.
--
-- !!! NEEDS FOUNDER APPROVAL BEFORE RUNNING IN PRODUCTION. NOT RUN AUTOMATICALLY. !!!
-- (decisions.md 2026-11-15: "category is mandatory ... prod backfill only with founder approval")
--
-- Run it once, by hand, inside a transaction, review the SELECT output, then COMMIT:
--     psql "$PROD_URL" -f scripts/prod-backfill-categories.sql
-- It ends with ROLLBACK by default; change the last line to COMMIT after reading the report.
--
-- What it does: for salons whose category is empty or not one of the active categories
-- (legacy values such as 'health'), it picks the category whose keywords appear most often
-- in the salon's active service names (EN/AZ/RU/PL keywords), falling back to the salon
-- name, then to 'Other'. Branches (parent_business_id set) are skipped; they use the
-- parent's category. The stored value is the English category name (business_categories.name).
-- It was applied to the LOCAL database on 2026-11-15 with exactly this logic.
-- ============================================================================
BEGIN;

CREATE TEMP TABLE _kw (slug text, pattern text) ON COMMIT DROP;
INSERT INTO _kw VALUES
  ('barbershop',   'beard|saqqal|barber|b[əe]rb[əe]r|бород|борода|барбер|broda'),
  ('nail-salon',   'manicur|pedicur|nail|d[ıi]rnaq|gel polish|маникюр|педикюр|ногт|paznok'),
  ('brows-lashes', 'brow|lash|qaş|kirpik|бров|ресниц|brwi|rz[ęe]s'),
  ('hair-salon',   'hair|cut|colou?r|saç|rəngl|стриж|окраш|волос|fryz|strzy|koloryz'),
  ('massage',      'massage|masaj|массаж|masa[żz]'),
  ('skin-care',    'facial|skin|cosmetolog|kosmetolog|üz təmiz|чистка лица|косметолог'),
  ('hair-removal', 'wax|epilat|epilyas|depilac|эпиляц|шугаринг|laser'),
  ('makeup',       'make-?up|makiyaj|макияж|makija'),
  ('tattoo-piercing', 'tattoo|piercing|tatu|pirsinq|тату|пирсинг|tatua'),
  ('dental',       'dental|stomatolog|стомат|dentyst'),
  ('spa-wellness', '\mspa\M|sauna|wellness|hammam'),
  ('fitness',      'fitness|yoga|yoqa|фитнес|йога|joga'),
  ('pet-grooming', 'groom|heyvan|груминг|piel[ęe]gnacja zwierz');

CREATE TEMP TABLE _assign ON COMMIT DROP AS
WITH target AS (
  SELECT b.id, b.name, b.category AS old_category
    FROM businesses b
   WHERE b.parent_business_id IS NULL
     AND (b.category IS NULL OR btrim(b.category) = ''
          OR NOT EXISTS (SELECT 1 FROM business_categories c WHERE c.active AND lower(c.name) = lower(b.category)))
     AND COALESCE(b.category, '') <> 'BRANCH'
), scored AS (
  SELECT t.id, k.slug,
         (SELECT COUNT(*) FROM services s WHERE s.business_id = t.id AND COALESCE(s.is_active, TRUE)
             AND lower(s.name) ~ k.pattern) * 10
         + (CASE WHEN lower(t.name) ~ k.pattern THEN 3 ELSE 0 END) AS score
    FROM target t CROSS JOIN _kw k
), best AS (
  SELECT DISTINCT ON (id) id, slug, score FROM scored ORDER BY id, score DESC,
         array_position(ARRAY['hair-salon','barbershop','nail-salon','brows-lashes','skin-care','massage',
                              'spa-wellness','hair-removal','makeup','tattoo-piercing','dental','fitness','pet-grooming'], slug)
)
SELECT t.id, t.name, t.old_category,
       COALESCE((SELECT c.name FROM business_categories c WHERE c.slug = CASE WHEN b.score > 0 THEN b.slug END),
                (SELECT name FROM business_categories WHERE slug = 'other')) AS new_category
  FROM target t LEFT JOIN best b ON b.id = t.id;

UPDATE businesses b SET category = a.new_category FROM _assign a WHERE a.id = b.id;

-- Report: review before committing.
SELECT id, name, old_category, new_category FROM _assign ORDER BY id;

ROLLBACK;  -- <- change to COMMIT only after the founder has approved the report above
