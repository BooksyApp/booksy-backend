-- #85: emails are now normalised to lowercase on register/login. Bring existing
-- rows in line. Rows whose lowercased form would collide with another account are
-- left untouched (rare; an operator can merge them) so this never fails a deploy.
UPDATE users u
SET email = LOWER(u.email)
WHERE u.email <> LOWER(u.email)
  AND NOT EXISTS (
      SELECT 1 FROM users v
      WHERE v.id <> u.id AND LOWER(v.email) = LOWER(u.email)
  );
