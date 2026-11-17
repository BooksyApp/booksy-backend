-- V155 also matched a contact-less walk-in to an existing record by NAME. Two different people
-- with the same name at one salon (two "Aytən"s) then shared one client and one history.
-- From now on a booking is matched to a client only by e-mail or phone within the salon; with
-- neither, every booking gets its own new client record.

CREATE OR REPLACE FUNCTION booqi_client_for_booking(p_business BIGINT, p_name TEXT, p_email TEXT, p_phone TEXT)
RETURNS BIGINT LANGUAGE plpgsql AS $$
DECLARE
    e   TEXT := NULLIF(LOWER(TRIM(p_email)), '');
    p   TEXT := NULLIF(TRIM(p_phone), '');
    pd  TEXT := NULLIF(regexp_replace(COALESCE(p_phone, ''), '[^0-9]', '', 'g'), '');
    n   TEXT := NULLIF(regexp_replace(TRIM(COALESCE(p_name, '')), '\s+', ' ', 'g'), '');
    cid BIGINT;
BEGIN
    IF p_business IS NULL OR (e IS NULL AND pd IS NULL AND n IS NULL) THEN
        RETURN NULL;
    END IF;
    IF e IS NOT NULL THEN
        SELECT id INTO cid FROM clients
         WHERE business_id = p_business AND COALESCE(status, 'ACTIVE') <> 'DELETED' AND LOWER(email) = e
         ORDER BY id LIMIT 1;
    END IF;
    IF cid IS NULL AND pd IS NOT NULL THEN
        SELECT id INTO cid FROM clients
         WHERE business_id = p_business AND COALESCE(status, 'ACTIVE') <> 'DELETED'
           AND regexp_replace(COALESCE(phone, ''), '[^0-9]', '', 'g') = pd
         ORDER BY id LIMIT 1;
    END IF;
    -- No name matching: without an e-mail or phone this is a new walk-in client.
    IF cid IS NULL THEN
        BEGIN
            INSERT INTO clients (business_id, first_name, last_name, email, phone, status)
            VALUES (p_business, COALESCE(split_part(n, ' ', 1), 'Client'),
                    NULLIF(substr(n, length(split_part(n, ' ', 1)) + 2), ''), e, p, 'ACTIVE')
            RETURNING id INTO cid;
        EXCEPTION WHEN unique_violation THEN   -- uq_clients_business_email: a concurrent insert won
            SELECT id INTO cid FROM clients
             WHERE business_id = p_business AND COALESCE(status, 'ACTIVE') <> 'DELETED' AND LOWER(email) = e
             ORDER BY id LIMIT 1;
        END;
    END IF;
    RETURN cid;
END $$;

-- Undo V155's name matches. Its backfill created the contact-less clients in its own run; any
-- of them holding more than one contact-less booking was a name match. The earliest booking
-- keeps the record, every later one gets a fresh record (and so do its sales).
-- (V155 created clients only for bookings, so it never name-matched an older record: every
-- contact-less orphan went to a client created in the same run.)
DO $$
DECLARE
    t   TIMESTAMP;
    r   RECORD;
    nid BIGINT;
BEGIN
    SELECT installed_on INTO t FROM flyway_schema_history WHERE version = '155' AND success;
    IF t IS NULL THEN RETURN; END IF;
    FOR r IN
        SELECT a.id AS appt_id, a.client_id AS old_id, c.business_id, c.first_name, c.last_name
          FROM appointments a JOIN clients c ON c.id = a.client_id
         WHERE NULLIF(TRIM(c.email), '') IS NULL AND NULLIF(TRIM(c.phone), '') IS NULL
           AND c.created_at BETWEEN t - INTERVAL '30 minutes' AND t + INTERVAL '1 minute'
           AND NULLIF(TRIM(a.client_email), '') IS NULL
           AND NULLIF(regexp_replace(COALESCE(a.client_phone, ''), '[^0-9]', '', 'g'), '') IS NULL
           AND a.id <> (SELECT a2.id FROM appointments a2 WHERE a2.client_id = a.client_id
                         ORDER BY a2.created_at, a2.id LIMIT 1)
         ORDER BY a.created_at, a.id
    LOOP
        INSERT INTO clients (business_id, first_name, last_name, status)
        VALUES (r.business_id, r.first_name, r.last_name, 'ACTIVE') RETURNING id INTO nid;
        UPDATE appointments SET client_id = nid WHERE id = r.appt_id;
        UPDATE sales SET client_id = nid WHERE appointment_id = r.appt_id AND client_id = r.old_id;
    END LOOP;
END $$;
