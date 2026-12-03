-- One account, several roles (customer + salon owner + salon staff). Additive only: users.role is untouched.

-- A refresh token remembers the app it was issued for (web | hub | admin), so a refresh never
-- re-mints the wrong audience for an account that is a customer AND salon staff.
ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS app VARCHAR(8);
UPDATE refresh_tokens r SET app = CASE u.role WHEN 'CUSTOMER' THEN 'web' WHEN 'ADMIN' THEN 'admin' ELSE 'hub' END
  FROM users u WHERE u.id = r.user_id AND r.app IS NULL;

-- "Which salons is this account on the team of" is asked at every sign-in and context lookup.
CREATE INDEX IF NOT EXISTS ix_staff_user_active ON staff (user_id) WHERE is_active;

-- A salon booqi's team built for an owner who already had a booqi account: the owner keeps their own
-- password; nobody sets or resets one.
ALTER TABLE assisted_salons ADD COLUMN IF NOT EXISTS existing_account BOOLEAN NOT NULL DEFAULT FALSE;

-- Device tokens carry the app that registered them. Old rows have none (or the "BUSINESS" default that every
-- unmarked registration got, including a customer's browser): default them by the account's role, so a
-- customer-born staff member's Business-app and customer-app devices are told apart from now on.
UPDATE device_tokens d SET app = CASE WHEN u.role = 'CUSTOMER' THEN 'CUSTOMER' ELSE 'BUSINESS' END
  FROM users u WHERE LOWER(u.email) = LOWER(d.owner_email)
   AND (d.app IS NULL OR (d.app = 'BUSINESS' AND u.role = 'CUSTOMER'));
