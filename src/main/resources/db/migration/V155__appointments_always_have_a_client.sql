-- Every booking belongs to a client record. Walk-ins and some web/hub bookings were stored
-- with only a typed name/email/phone (client_id NULL); the salon's client list then showed
-- them with no id — after the UUID migration that is a row with "id": null, which crashed the
-- hub calendar. Now the client is found (email, then phone, then — for a name-only walk-in — the
-- same name with no contact details) or created, both for every new booking and, once, for the
-- existing ones. Same matching as ClientService.resolveOrCreate, plus the name-only case.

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
    IF cid IS NULL AND e IS NULL AND pd IS NULL THEN
        SELECT id INTO cid FROM clients
         WHERE business_id = p_business AND COALESCE(status, 'ACTIVE') <> 'DELETED'
           AND NULLIF(TRIM(email), '') IS NULL AND NULLIF(TRIM(phone), '') IS NULL
           AND LOWER(TRIM(first_name || ' ' || COALESCE(last_name, ''))) = LOWER(n)
         ORDER BY id LIMIT 1;
    END IF;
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

CREATE OR REPLACE FUNCTION booqi_link_appointment_client() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.client_id IS NULL OR NEW.client_id = 0 THEN
        NEW.client_id := booqi_client_for_booking(NEW.business_id, NEW.client_name, NEW.client_email, NEW.client_phone);
    END IF;
    RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS trg_appointments_link_client ON appointments;
CREATE TRIGGER trg_appointments_link_client
    BEFORE INSERT ON appointments
    FOR EACH ROW EXECUTE FUNCTION booqi_link_appointment_client();

-- The existing ones, oldest first (the first booking's name becomes the record's name).
DO $$
DECLARE r RECORD;
BEGIN
    FOR r IN SELECT id, business_id, client_name, client_email, client_phone FROM appointments
             WHERE client_id IS NULL OR client_id = 0 ORDER BY created_at, id
    LOOP
        UPDATE appointments
           SET client_id = booqi_client_for_booking(r.business_id, r.client_name, r.client_email, r.client_phone)
         WHERE id = r.id;
    END LOOP;
END $$;
