-- #275: two active services with the same name in one business is a data-entry
-- mistake, not a feature. First rename any existing active collisions (append a
-- suffix to all but the oldest), then enforce uniqueness case-insensitively.
WITH d AS (
    SELECT id,
           row_number() OVER (PARTITION BY business_id, lower(name) ORDER BY id) AS rn
    FROM services
    WHERE is_active
)
UPDATE services s
   SET name = s.name || ' (' || d.rn || ')'
  FROM d
 WHERE d.id = s.id AND d.rn > 1;

CREATE UNIQUE INDEX IF NOT EXISTS uq_services_business_name
    ON services (business_id, lower(name))
    WHERE is_active;
