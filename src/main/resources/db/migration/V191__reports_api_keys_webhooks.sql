-- FG-W5-07 (custom report builder) and FG-W5-11 (open API, keys, webhooks).
-- All new tables use a UUID primary key: nothing numeric leaves the server.

-- A salon's saved reports. The definition is validated against the server-side whitelist on save
-- and again on every run; it is never turned into SQL as written.
CREATE TABLE IF NOT EXISTS report_definitions (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name        VARCHAR(120) NOT NULL,
    definition  JSONB        NOT NULL,
    created_by  BIGINT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (business_id, name)
);

-- API keys: only the SHA-256 of the key is stored. key_prefix is the first characters, shown in the
-- hub so the owner can tell keys apart.
CREATE TABLE IF NOT EXISTS api_keys (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    business_id  BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name         VARCHAR(120) NOT NULL,
    key_prefix   VARCHAR(16)  NOT NULL,
    key_hash     CHAR(64)     NOT NULL UNIQUE,
    scopes       TEXT[]       NOT NULL,
    created_by   BIGINT,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS ix_api_keys_business ON api_keys (business_id);

CREATE TABLE IF NOT EXISTS webhook_endpoints (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    business_id BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    url         TEXT        NOT NULL,
    events      TEXT[]      NOT NULL,
    secret      TEXT        NOT NULL,   -- HMAC signing key; the receiver needs the same value
    active      BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS ix_webhook_endpoints_business ON webhook_endpoints (business_id) WHERE active;

CREATE TABLE IF NOT EXISTS webhook_deliveries (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    endpoint_id      UUID        NOT NULL REFERENCES webhook_endpoints (id) ON DELETE CASCADE,
    business_id      BIGINT      NOT NULL,
    event_type       VARCHAR(40) NOT NULL,
    payload          JSONB       NOT NULL,
    status           VARCHAR(10) NOT NULL DEFAULT 'PENDING',   -- PENDING | SUCCESS | FAILED
    attempts         INT         NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_status_code INT,
    last_error       VARCHAR(300),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    delivered_at     TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS ix_webhook_deliveries_due ON webhook_deliveries (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS ix_webhook_deliveries_endpoint ON webhook_deliveries (endpoint_id, created_at DESC);

-- Events are captured by the database, so no writer (hub, customer app, import, open API) can
-- forget one. A row is queued only for an active endpoint that subscribed to the event.
CREATE OR REPLACE FUNCTION webhook_queue(p_business BIGINT, p_event TEXT, p_data JSONB) RETURNS VOID
LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO webhook_deliveries (endpoint_id, business_id, event_type, payload)
    SELECT e.id, e.business_id, p_event, p_data
      FROM webhook_endpoints e
     WHERE e.business_id = p_business AND e.active AND p_event = ANY (e.events);
END;
$$;

CREATE OR REPLACE FUNCTION webhook_booking_event() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
DECLARE
    ev TEXT;
BEGIN
    IF TG_OP = 'INSERT' THEN
        ev := 'booking.created';
    ELSIF NEW.status = 'CANCELLED' AND OLD.status IS DISTINCT FROM 'CANCELLED' THEN
        ev := 'booking.cancelled';
    ELSIF (OLD.status, OLD.appointment_date, OLD.start_time, OLD.end_time, OLD.staff_id, OLD.service_id,
           OLD.client_id, OLD.price, OLD.payment_status)
          IS DISTINCT FROM
          (NEW.status, NEW.appointment_date, NEW.start_time, NEW.end_time, NEW.staff_id, NEW.service_id,
           NEW.client_id, NEW.price, NEW.payment_status) THEN
        ev := 'booking.updated';
    ELSE
        RETURN NEW;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM webhook_endpoints WHERE business_id = NEW.business_id AND active AND ev = ANY (events)) THEN
        RETURN NEW;
    END IF;
    PERFORM webhook_queue(NEW.business_id, ev, jsonb_build_object(
        'id', NEW.public_id,
        'status', NEW.status,
        'date', NEW.appointment_date,
        'startTime', NEW.start_time,
        'endTime', NEW.end_time,
        'serviceId', (SELECT public_id FROM services WHERE id = NEW.service_id),
        'staffId', (SELECT public_id FROM staff WHERE id = NEW.staff_id),
        'clientId', (SELECT public_id FROM clients WHERE id = NEW.client_id),
        'clientName', NEW.client_name,
        'price', NEW.price,
        'paymentStatus', NEW.payment_status));
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION webhook_client_event() RETURNS TRIGGER
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM webhook_endpoints WHERE business_id = NEW.business_id AND active AND 'client.created' = ANY (events)) THEN
        RETURN NEW;
    END IF;
    PERFORM webhook_queue(NEW.business_id, 'client.created', jsonb_build_object(
        'id', NEW.public_id,
        'firstName', NEW.first_name,
        'lastName', NEW.last_name,
        'email', NEW.email,
        'phone', NEW.phone));
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS webhook_booking_insert ON appointments;
CREATE TRIGGER webhook_booking_insert AFTER INSERT ON appointments
    FOR EACH ROW EXECUTE FUNCTION webhook_booking_event();
DROP TRIGGER IF EXISTS webhook_booking_update ON appointments;
CREATE TRIGGER webhook_booking_update AFTER UPDATE ON appointments
    FOR EACH ROW EXECUTE FUNCTION webhook_booking_event();
DROP TRIGGER IF EXISTS webhook_client_insert ON clients;
CREATE TRIGGER webhook_client_insert AFTER INSERT ON clients
    FOR EACH ROW EXECUTE FUNCTION webhook_client_event();
