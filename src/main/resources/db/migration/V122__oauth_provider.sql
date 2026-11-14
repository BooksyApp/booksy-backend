-- Which identity provider created this account via "Continue with Google/Apple".
-- Null for accounts created with an email and password.
ALTER TABLE users ADD COLUMN oauth_provider VARCHAR(16);
