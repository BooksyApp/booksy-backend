-- LR-03 backfill: a salon signed up with "Only me" got one staff row for the owner that was
-- never linked to the owner's account (staff.user_id NULL), so "my calendar" was empty.
-- Link it only where it is unambiguous: the salon has exactly one staff row, it is unlinked,
-- the owner is not linked to any row yet, and the row is the owner's own — same sign-in
-- email, or (the hub sent no email until now) the same phone and the same full name.
UPDATE staff s
SET user_id = b.owner_id, updated_at = NOW()
FROM businesses b
JOIN users u ON u.id = b.owner_id
WHERE s.business_id = b.id
  AND s.user_id IS NULL
  AND (SELECT COUNT(*) FROM staff x WHERE x.business_id = b.id) = 1
  AND NOT EXISTS (SELECT 1 FROM staff o WHERE o.user_id = b.owner_id AND o.business_id = b.id)
  AND (
        (s.email IS NOT NULL AND LOWER(TRIM(s.email)) = LOWER(u.email))
     OR (s.email IS NULL AND s.phone IS NOT NULL AND s.phone = u.phone
         AND LOWER(TRIM(s.name)) = LOWER(TRIM(COALESCE(u.first_name, '') || ' ' || COALESCE(u.last_name, ''))))
      );
