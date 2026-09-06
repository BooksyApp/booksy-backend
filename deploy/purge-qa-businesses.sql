-- #495: remove QA/test businesses from production.
--
-- NOT a Flyway migration. This is an operational one-off: it deletes data, and
-- Flyway would re-run it against every environment. Run it by hand, once, after
-- reading the whole file.
--
-- ORDER MATTERS. Land the listability filter first (PublicStudioService, already
-- merged): it stops abandoned signups from reappearing in the public directory.
-- Purging before that is wasted work, because the next abandoned registration
-- refills the list.
--
-- ── Before you run anything ────────────────────────────────────────────────────
--   1. ./deploy/backup.sh            take the snapshot
--   2. verify the snapshot RESTORES into a scratch database. An untested backup
--      is not a backup, and everything below is irreversible.
--   3. run STEP 1 and read the list yourself. Do not skip this — the pattern
--      match is a heuristic, and a real salon called "Test Beauty" would match.
--
-- ── STEP 1 — dry run. Read this output before deleting anything. ───────────────
SELECT b.id,
       b.name,
       b.status,
       b.created_at,
       (SELECT count(*) FROM appointments a WHERE a.business_id = b.id) AS appointments,
       (SELECT count(*) FROM staff       s WHERE s.business_id = b.id) AS staff,
       (SELECT count(*) FROM services    v WHERE v.business_id = b.id) AS services,
       (SELECT count(*) FROM sales       l WHERE l.business_id = b.id) AS sales
FROM businesses b
WHERE b.name ~* '^(qa|test)\M'          -- "QA ...", "test", "QA Test Salon ..."
   OR b.name ~* '(audit|verify)[ _-]?[0-9]{4,}'   -- "QA Audit Salon 1788628592"
ORDER BY b.id;

-- A row with appointments > 0 or sales > 0 is NOT test data. Stop and inspect it
-- by hand; a real customer booked there.

-- ── STEP 2 — the businesses you decided to remove ─────────────────────────────
-- Replace the id list with the ids YOU confirmed in step 1. Never run this with a
-- pattern in place of explicit ids.
BEGIN;

CREATE TEMP TABLE qa_purge (business_id BIGINT PRIMARY KEY);
INSERT INTO qa_purge (business_id) VALUES
    -- (1), (2), (3), (4), (5), (6), (7), (8), (10)
    ;

-- Refuse to proceed if anything real slipped into the list.
DO $$
DECLARE offending BIGINT;
BEGIN
    SELECT q.business_id INTO offending
    FROM qa_purge q
    WHERE EXISTS (SELECT 1 FROM sales s WHERE s.business_id = q.business_id)
       OR EXISTS (SELECT 1 FROM appointments a
                  WHERE a.business_id = q.business_id AND a.status = 'COMPLETED')
    LIMIT 1;
    IF offending IS NOT NULL THEN
        RAISE EXCEPTION 'business % has completed appointments or sales — not test data', offending;
    END IF;
END $$;

DELETE FROM appointments     WHERE business_id IN (SELECT business_id FROM qa_purge);
DELETE FROM staff_working_hours WHERE staff_id IN
        (SELECT id FROM staff WHERE business_id IN (SELECT business_id FROM qa_purge));
DELETE FROM staff            WHERE business_id IN (SELECT business_id FROM qa_purge);
DELETE FROM services         WHERE business_id IN (SELECT business_id FROM qa_purge);
DELETE FROM business_hours   WHERE business_id IN (SELECT business_id FROM qa_purge);
DELETE FROM invitations      WHERE business_id IN (SELECT business_id FROM qa_purge);
DELETE FROM clients          WHERE business_id IN (SELECT business_id FROM qa_purge);
DELETE FROM businesses       WHERE id          IN (SELECT business_id FROM qa_purge);

-- Read the row counts above. If anything looks wrong: ROLLBACK;
-- Otherwise:
-- COMMIT;
ROLLBACK;   -- deliberate default. Change to COMMIT only when you are sure.

-- ── STEP 3 — verify ───────────────────────────────────────────────────────────
-- SELECT count(*) FROM businesses;                       -- expected total
-- curl -s https://<host>/api/public/studios | jq length  -- only bookable salons
