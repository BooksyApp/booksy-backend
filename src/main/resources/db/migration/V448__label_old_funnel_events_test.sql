-- Funnel events recorded before the origin label existed (before V447 deploy, 2026-12-05 11:00 UTC) all come
-- from the founder's own test devices and Google/Apple reviewers: label them TEST so reports hide them.
-- Idempotent: only touches rows that still have no label.
UPDATE funnel_events SET origin = 'TEST' WHERE origin IS NULL AND created_at < TIMESTAMP '2026-12-05 11:00:00';
