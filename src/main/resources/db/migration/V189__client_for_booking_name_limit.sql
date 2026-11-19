-- A booking whose client name has a word longer than clients.first_name/last_name (varchar 100)
-- made the auto-link trigger fail, and the hub showed it as 'slot already booked'. Clip the parts.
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
            VALUES (p_business, COALESCE(NULLIF(left(split_part(n, ' ', 1), 100), ''), 'Client'),
                    NULLIF(left(substr(n, length(split_part(n, ' ', 1)) + 2), 100), ''), e, p, 'ACTIVE')
            RETURNING id INTO cid;
        EXCEPTION WHEN unique_violation THEN   -- uq_clients_business_email: a concurrent insert won
            SELECT id INTO cid FROM clients
             WHERE business_id = p_business AND COALESCE(status, 'ACTIVE') <> 'DELETED' AND LOWER(email) = e
             ORDER BY id LIMIT 1;
        END;
    END IF;
    RETURN cid;
END $$;
