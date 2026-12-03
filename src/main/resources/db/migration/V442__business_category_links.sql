-- A salon can have several categories. businesses.category stays as the PRIMARY one
-- (= position 0) so installed apps and old hub builds keep working unchanged; this table
-- is the full, ordered list. The catalog is business_categories (V83).
INSERT INTO business_categories (slug, name, sort_order) VALUES ('other', 'Other', 999)
ON CONFLICT (slug) DO NOTHING;

CREATE TABLE business_category_links (
    business_id   BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    category_slug VARCHAR(64) NOT NULL REFERENCES business_categories (slug) ON UPDATE CASCADE ON DELETE CASCADE,
    position      SMALLINT    NOT NULL DEFAULT 0,
    PRIMARY KEY (business_id, category_slug)
);

-- "which salons are in category X" (public search / filter).
CREATE INDEX idx_business_category_links_slug ON business_category_links (category_slug);

-- One primary link per existing salon, from the value it already has. A name or slug that is
-- in the catalog maps to it; a free-text legacy value (e.g. a branch) maps to "other" so the
-- salon does not suddenly read as "missing category" in the readiness check.
INSERT INTO business_category_links (business_id, category_slug, position)
SELECT b.id,
       COALESCE((SELECT c.slug FROM business_categories c
                  WHERE lower(c.name) = lower(trim(b.category)) OR c.slug = lower(trim(b.category))
                  ORDER BY c.id LIMIT 1), 'other'),
       0
  FROM businesses b
 WHERE b.category IS NOT NULL AND trim(b.category) <> '';
