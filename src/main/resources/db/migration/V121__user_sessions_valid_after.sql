-- "End sessions" used to delete refresh tokens only: the access token already in the
-- attacker's hands kept working for the rest of its 24 hours. Tokens issued at or before
-- this moment are now refused at the edge (EdgeAuthenticationFilter).
ALTER TABLE users ADD COLUMN IF NOT EXISTS sessions_valid_after TIMESTAMPTZ;
