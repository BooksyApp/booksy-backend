-- FG-W4-08: a salon may freeze a member's plan for some days. The renewal moves by the same
-- days (renews_at), and online booking at that salon is closed while frozen_until is ahead.
ALTER TABLE client_memberships ADD COLUMN IF NOT EXISTS frozen_until TIMESTAMP;
