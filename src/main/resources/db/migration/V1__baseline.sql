-- Consolidated Flyway baseline migration
-- Combines all legacy service migrations into a single baseline
-- Database: booksy_platform

-- From: auth-service/V1__init.sql

CREATE TABLE IF NOT EXISTS users (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(255) UNIQUE NOT NULL,
    password_hash  VARCHAR(255)        NOT NULL,
    first_name     VARCHAR(100),
    last_name      VARCHAR(100),
    phone          VARCHAR(50),
    role           VARCHAR(50) NOT NULL DEFAULT 'BUSINESS_OWNER',
    is_active      BOOLEAN DEFAULT true,
    email_verified BOOLEAN DEFAULT false,
    created_at     TIMESTAMP DEFAULT NOW(),
    updated_at     TIMESTAMP DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS refresh_tokens (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token      VARCHAR(512) UNIQUE NOT NULL,
    expires_at TIMESTAMP    NOT NULL,
    created_at TIMESTAMP DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_users_email              ON users (email);
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_token     ON refresh_tokens (token);
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_user_id   ON refresh_tokens (user_id);

-- From: booking-service/V1__init.sql

CREATE TABLE IF NOT EXISTS services (
    id           BIGSERIAL PRIMARY KEY,
    business_id  INT,
    name         VARCHAR(255),
    price        DECIMAL(10, 2),
    duration     INT,
    description  TEXT,
    service_type VARCHAR(50),
    category_id  INT,
    is_active    BOOLEAN DEFAULT true,
    is_visible   BOOLEAN DEFAULT true,
    created_at   TIMESTAMP DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS appointments (
    id               BIGSERIAL PRIMARY KEY,
    business_id      INT,
    staff_id         INT,
    client_id        INT,
    service_id       INT,
    appointment_date DATE,
    start_time       TIME,
    end_time         TIME,
    status           VARCHAR(20),
    payment_status   VARCHAR(20),
    service_name     VARCHAR(255),
    client_name      VARCHAR(255),
    client_phone     VARCHAR(50),
    client_email     VARCHAR(255),
    price            DECIMAL(10, 2),
    color            VARCHAR(20),
    notes            TEXT,
    created_at       TIMESTAMP DEFAULT NOW(),
    updated_at       TIMESTAMP DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_appointments_business_id      ON appointments (business_id);
CREATE INDEX IF NOT EXISTS idx_appointments_staff_id         ON appointments (staff_id);
CREATE INDEX IF NOT EXISTS idx_appointments_appointment_date ON appointments (appointment_date);
CREATE INDEX IF NOT EXISTS idx_appointments_status           ON appointments (status);
CREATE INDEX IF NOT EXISTS idx_services_business_id          ON services (business_id);

-- From: booking-service/V2__sales_and_clients.sql

CREATE TABLE IF NOT EXISTS sales (
    id                 BIGSERIAL PRIMARY KEY,
    business_id        INT          NOT NULL,
    staff_id           INT,
    client_id          INT,
    client_name        VARCHAR(255),
    client_phone       VARCHAR(50),
    client_email       VARCHAR(255),
    sale_date          DATE         NOT NULL DEFAULT CURRENT_DATE,
    sale_time          TIME         NOT NULL DEFAULT CURRENT_TIME,
    subtotal           DECIMAL(10,2) NOT NULL DEFAULT 0,
    discount_amount    DECIMAL(10,2) DEFAULT 0,
    discount_percent   DECIMAL(5,2)  DEFAULT 0,
    tip_amount         DECIMAL(10,2) DEFAULT 0,
    tip_percent        DECIMAL(5,2)  DEFAULT 0,
    total              DECIMAL(10,2) NOT NULL DEFAULT 0,
    payment_method     VARCHAR(50)  DEFAULT 'CASH',
    payment_amount     DECIMAL(10,2) DEFAULT 0,
    change_amount      DECIMAL(10,2) DEFAULT 0,
    split_cash_amount  DECIMAL(10,2),
    split_card_amount  DECIMAL(10,2),
    status             VARCHAR(20)  DEFAULT 'COMPLETED',
    notes              TEXT,
    bill_number        VARCHAR(50),
    bill_id            VARCHAR(100),
    created_at         TIMESTAMP    DEFAULT NOW(),
    updated_at         TIMESTAMP    DEFAULT NOW()
);

-- Line items for sales
CREATE TABLE IF NOT EXISTS sale_items (
    id           BIGSERIAL PRIMARY KEY,
    sale_id      BIGINT       NOT NULL REFERENCES sales(id) ON DELETE CASCADE,
    service_id   INT,
    service_name VARCHAR(255),
    service_type VARCHAR(50),
    quantity     INT          DEFAULT 1,
    unit_price   DECIMAL(10,2),
    total_price  DECIMAL(10,2),
    duration     VARCHAR(50),
    notes        TEXT
);

-- Lightweight clients table (for manual client creation in the admin dashboard)
CREATE TABLE IF NOT EXISTS clients (
    id                        BIGSERIAL PRIMARY KEY,
    business_id               INT          NOT NULL,
    first_name                VARCHAR(100) NOT NULL,
    last_name                 VARCHAR(100),
    email                     VARCHAR(255),
    phone                     VARCHAR(50),
    birthday                  DATE,
    gender                    VARCHAR(20),
    address                   TEXT,
    city                      VARCHAR(100),
    state                     VARCHAR(100),
    zip_code                  VARCHAR(20),
    country                   VARCHAR(100),
    notes                     TEXT,
    avatar_url                VARCHAR(500),
    preferred_language        VARCHAR(20),
    preferred_contact_method  VARCHAR(50),
    status                    VARCHAR(20)  DEFAULT 'ACTIVE',
    allow_marketing_emails    BOOLEAN,
    allow_sms_notifications   BOOLEAN,
    created_at                TIMESTAMP    DEFAULT NOW(),
    updated_at                TIMESTAMP    DEFAULT NOW()
);

-- Indexes
CREATE INDEX IF NOT EXISTS idx_sales_business_id   ON sales(business_id);
CREATE INDEX IF NOT EXISTS idx_sales_sale_date      ON sales(sale_date);
CREATE INDEX IF NOT EXISTS idx_sales_staff_id       ON sales(staff_id);
CREATE INDEX IF NOT EXISTS idx_sale_items_sale_id   ON sale_items(sale_id);
CREATE INDEX IF NOT EXISTS idx_clients_business_id  ON clients(business_id);
CREATE INDEX IF NOT EXISTS idx_clients_email        ON clients(email);

-- From: booking-service/V3__constraints_and_timezone.sql

-- 0. appointment_id FK on sales (needed for analytics revenue join)
ALTER TABLE sales
  ADD COLUMN IF NOT EXISTS appointment_id BIGINT REFERENCES appointments(id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_sales_appointment_id ON sales(appointment_id);

-- 1. appointment status check
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointment_status;
ALTER TABLE appointments ADD CONSTRAINT chk_appointment_status
  CHECK (status IN ('PENDING','CONFIRMED','COMPLETED','CANCELLED'));

-- 2. appointment payment_status check
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_payment_status;
ALTER TABLE appointments ADD CONSTRAINT chk_payment_status
  CHECK (payment_status IN ('PENDING','PAID','REFUNDED','WAIVED') OR payment_status IS NULL);

-- 3. timezone column for appointments
ALTER TABLE appointments
  ADD COLUMN IF NOT EXISTS timezone VARCHAR(50) DEFAULT 'UTC';

-- 4. Prevent negative prices in services
ALTER TABLE services DROP CONSTRAINT IF EXISTS chk_service_price_non_negative;
ALTER TABLE services ADD CONSTRAINT chk_service_price_non_negative
  CHECK (price >= 0 OR price IS NULL);

-- 5. Prevent negative totals in sales
ALTER TABLE sales DROP CONSTRAINT IF EXISTS chk_sale_total_non_negative;
ALTER TABLE sales ADD CONSTRAINT chk_sale_total_non_negative
  CHECK (total >= 0);

-- 6. Discount cannot exceed subtotal
ALTER TABLE sales DROP CONSTRAINT IF EXISTS chk_discount_not_exceed_subtotal;
ALTER TABLE sales ADD CONSTRAINT chk_discount_not_exceed_subtotal
  CHECK (discount_amount <= subtotal OR discount_amount IS NULL);

-- 7. Idempotency key column + unique constraint
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(100);
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS uq_appointments_idempotency_key;
ALTER TABLE appointments ADD CONSTRAINT uq_appointments_idempotency_key UNIQUE (idempotency_key);

-- 8. start_time must be before end_time
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_time_order;
ALTER TABLE appointments ADD CONSTRAINT chk_time_order
  CHECK (start_time < end_time OR start_time IS NULL OR end_time IS NULL);

-- From: booking-service/V4__no_double_booking_constraint.sql

-- inserted — the second INSERT throws a 23P01 exclusion_violation, regardless of
-- transaction isolation level or race conditions in application code.

-- Required extension for range overlap operators
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Remove any overlapping rows that exist before adding the constraint
-- (should be none in production, but safety net for test environments)
-- This CTE finds and keeps only the earliest booking per conflicting pair
DO $$
DECLARE
  overlap_count INT;
BEGIN
  SELECT COUNT(*) INTO overlap_count
  FROM appointments a
  JOIN appointments b ON
    a.id < b.id
    AND a.staff_id = b.staff_id
    AND a.appointment_date = b.appointment_date
    AND a.start_time < b.end_time
    AND a.end_time > b.start_time
    AND a.status != 'CANCELLED'
    AND b.status != 'CANCELLED';

  IF overlap_count > 0 THEN
    RAISE WARNING 'Found % overlapping appointment pair(s). Cancelling duplicates before adding constraint.', overlap_count;
    -- Cancel the later booking in each conflicting pair (keep the earlier-created one)
    UPDATE appointments SET status = 'CANCELLED'
    WHERE id IN (
      SELECT DISTINCT b.id
      FROM appointments a
      JOIN appointments b ON
        a.id < b.id
        AND a.staff_id = b.staff_id
        AND a.appointment_date = b.appointment_date
        AND a.start_time < b.end_time
        AND a.end_time > b.start_time
        AND a.status != 'CANCELLED'
        AND b.status != 'CANCELLED'
    );
  END IF;
END $$;

-- THE KEY CONSTRAINT: no two non-cancelled appointments for the same staff
-- can overlap in time on the same date.
-- tsrange '[)' = half-open interval: [start, end) — end-time is exclusive
-- so back-to-back bookings (10:00-11:00 and 11:00-12:00) are allowed.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;
ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
  EXCLUDE USING gist (
    staff_id         WITH =,
    appointment_date WITH =,
    tsrange(
      appointment_date + start_time,
      appointment_date + end_time,
      '[)'
    ) WITH &&
  )
  WHERE (status != 'CANCELLED' AND start_time IS NOT NULL AND end_time IS NOT NULL);

-- Index to make the exclusion check fast
CREATE INDEX IF NOT EXISTS idx_appointments_staff_date_times
  ON appointments (staff_id, appointment_date, start_time, end_time)
  WHERE status != 'CANCELLED';

-- From: business-hours-service/V1__init.sql

    day_of_week VARCHAR(20) NOT NULL,  -- MONDAY, TUESDAY, etc.
    start_time TIME,
    end_time TIME,
    is_enabled BOOLEAN DEFAULT true,
    created_at TIMESTAMP DEFAULT NOW(),
    updated_at TIMESTAMP DEFAULT NOW(),
    UNIQUE(business_id, day_of_week)
);

-- Seed default Mon-Fri 9-17 for business_id=1 as example
INSERT INTO business_hours (business_id, day_of_week, start_time, end_time, is_enabled) VALUES
(1, 'MONDAY',    '09:00', '17:00', true),
(1, 'TUESDAY',   '09:00', '17:00', true),
(1, 'WEDNESDAY', '09:00', '17:00', true),
(1, 'THURSDAY',  '09:00', '17:00', true),
(1, 'FRIDAY',    '09:00', '17:00', true),
(1, 'SATURDAY',  '10:00', '15:00', false),
(1, 'SUNDAY',    '10:00', '15:00', false)
ON CONFLICT DO NOTHING;

CREATE INDEX IF NOT EXISTS idx_business_hours_business_id ON business_hours(business_id);

-- From: business-service/V1__init.sql

CREATE TABLE IF NOT EXISTS businesses (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(255),
    address     TEXT,
    latitude    DOUBLE PRECISION,
    longitude   DOUBLE PRECISION,
    description TEXT,
    phone       VARCHAR(50),
    website     VARCHAR(255),
    category    VARCHAR(100),
    status      VARCHAR(20)  DEFAULT 'ACTIVE',
    owner_id    BIGINT,
    created_at  TIMESTAMP    DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS categories (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(100),
    business_id INT,
    created_at  TIMESTAMP DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS services (
    id           BIGSERIAL PRIMARY KEY,
    business_id  INT,
    name         VARCHAR(255),
    price        DECIMAL(10, 2),
    duration     INT,
    description  TEXT,
    service_type VARCHAR(50),
    category_id  INT,
    is_active    BOOLEAN   DEFAULT true,
    is_visible   BOOLEAN   DEFAULT true,
    created_at   TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_services_category FOREIGN KEY (category_id) REFERENCES categories (id) ON DELETE SET NULL
);

CREATE TABLE IF NOT EXISTS staff (
    id          BIGSERIAL PRIMARY KEY,
    business_id INT,
    name        VARCHAR(255),
    position    VARCHAR(100),
    is_active   BOOLEAN   DEFAULT true,
    created_at  TIMESTAMP DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_businesses_status      ON businesses (status);
CREATE INDEX IF NOT EXISTS idx_businesses_owner_id    ON businesses (owner_id);
CREATE INDEX IF NOT EXISTS idx_categories_business_id ON categories (business_id);
CREATE INDEX IF NOT EXISTS idx_services_business_id   ON services (business_id);
CREATE INDEX IF NOT EXISTS idx_staff_business_id      ON staff (business_id);

-- From: invitation-service/V1__init.sql

    client_email  VARCHAR(255),
    client_name   VARCHAR(255),
    referral_code VARCHAR(100) UNIQUE,
    status        VARCHAR(20)  DEFAULT 'PENDING',
    invited_by    BIGINT,
    message       TEXT,
    created_at    TIMESTAMP    DEFAULT NOW(),
    expires_at    TIMESTAMP,
    sent_at       TIMESTAMP,
    accepted_at   TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_invitations_business_id  ON invitations(business_id);
CREATE INDEX IF NOT EXISTS idx_invitations_referral_code ON invitations(referral_code);
CREATE INDEX IF NOT EXISTS idx_invitations_email         ON invitations(client_email);

-- From: notification-service/V1__init.sql

    recipient_email VARCHAR(255),
    recipient_phone VARCHAR(50),
    type VARCHAR(50) NOT NULL,  -- BOOKING_CONFIRMED, BOOKING_CANCELLED, BOOKING_REMINDER
    status VARCHAR(20) NOT NULL DEFAULT 'SENT',  -- SENT, FAILED, PENDING
    subject VARCHAR(255),
    body TEXT,
    error_message TEXT,
    created_at TIMESTAMP DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_notification_log_booking_id ON notification_log(booking_id);

-- From: service-catalog-service/V1__init.sql

    name VARCHAR(100) NOT NULL,
    description TEXT,
    created_at TIMESTAMP DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS services (
    id BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL,
    category_id BIGINT REFERENCES categories(id),
    name VARCHAR(255) NOT NULL,
    description TEXT,
    duration INT NOT NULL DEFAULT 60,
    price DECIMAL(10,2),
    service_type VARCHAR(50) DEFAULT 'standard',
    is_active BOOLEAN DEFAULT true,
    is_visible BOOLEAN DEFAULT true,
    created_at TIMESTAMP DEFAULT NOW(),
    updated_at TIMESTAMP DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS service_staff_assignments (
    id BIGSERIAL PRIMARY KEY,
    service_id BIGINT NOT NULL REFERENCES services(id) ON DELETE CASCADE,
    staff_id BIGINT NOT NULL,
    created_at TIMESTAMP DEFAULT NOW(),
    UNIQUE(service_id, staff_id)
);

CREATE INDEX IF NOT EXISTS idx_services_business_id ON services(business_id);
CREATE INDEX IF NOT EXISTS idx_service_staff_service_id ON service_staff_assignments(service_id);
CREATE INDEX IF NOT EXISTS idx_service_staff_staff_id ON service_staff_assignments(staff_id);
CREATE INDEX IF NOT EXISTS idx_categories_business_id ON categories(business_id);

-- From: service-catalog-service/V2__add_missing_columns.sql


-- From: service-catalog-service/V3__add_addons_and_quick_sale.sql

    id           BIGSERIAL PRIMARY KEY,
    business_id  BIGINT NOT NULL,
    name         VARCHAR(255) NOT NULL,
    description  TEXT,
    price        DECIMAL(10, 2),
    price_type   VARCHAR(20)  DEFAULT 'FIXED',
    color        VARCHAR(50),
    is_active    BOOLEAN      DEFAULT true,
    is_visible   BOOLEAN      DEFAULT true,
    created_at   TIMESTAMP    DEFAULT NOW(),
    updated_at   TIMESTAMP    DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS quick_sale_items (
    id               BIGSERIAL PRIMARY KEY,
    business_id      BIGINT NOT NULL,
    service_id       BIGINT NOT NULL,
    service_name     VARCHAR(255),
    service_type     VARCHAR(50) DEFAULT 'SERVICE',
    duration_minutes INT,
    price            DECIMAL(10, 2),
    price_type       VARCHAR(20) DEFAULT 'FIXED',
    color            VARCHAR(50),
    display_order    INT         DEFAULT 0,
    created_at       TIMESTAMP   DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_addons_business_id         ON addons (business_id);
CREATE INDEX IF NOT EXISTS idx_quick_sale_items_business  ON quick_sale_items (business_id);

-- From: service-catalog-service/V4__reconcile_shared_columns.sql

-- migrates first. business-service/V1 and booking-service/V1 both declare
-- `services` (and business-service declares `categories`) with business_id INT and
-- no updated_at, using CREATE TABLE IF NOT EXISTS. If one of them wins the race,
-- this service — whose entities map business_id to a Java Long (BIGINT) and write
-- updated_at — either fails Hibernate schema validation or errors on UPDATE with
-- "column updated_at does not exist".
--
-- These idempotent statements align the schema regardless of creation order
-- (mirrors staff-service/V3__reconcile_staff_columns.sql). Re-running is a no-op:
-- ADD COLUMN IF NOT EXISTS is idempotent, and ALTER COLUMN ... TYPE BIGINT is a
-- no-op when the column is already BIGINT.
ALTER TABLE services   ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP DEFAULT NOW();
ALTER TABLE services   ALTER COLUMN business_id TYPE BIGINT;
ALTER TABLE categories ALTER COLUMN business_id TYPE BIGINT;

-- From: service-catalog-service/V5__service_color_and_price_type.sql

-- Add them here. Idempotent (IF NOT EXISTS) so re-running is a no-op.
ALTER TABLE services ADD COLUMN IF NOT EXISTS color      VARCHAR(50);
ALTER TABLE services ADD COLUMN IF NOT EXISTS price_type VARCHAR(20) DEFAULT 'FIXED';

-- From: service-catalog-service/V6__service_flags.sql

-- Add the two missing boolean columns so those toggles actually persist.
-- Idempotent (IF NOT EXISTS) so re-running is a no-op.
ALTER TABLE services ADD COLUMN IF NOT EXISTS mobile_service      BOOLEAN DEFAULT FALSE;
ALTER TABLE services ADD COLUMN IF NOT EXISTS virtual_appointment BOOLEAN DEFAULT FALSE;

-- From: service-catalog-service/V7__service_scheduling.sql

ALTER TABLE services ADD COLUMN IF NOT EXISTS padding_before   INTEGER DEFAULT 0;
ALTER TABLE services ADD COLUMN IF NOT EXISTS padding_after    INTEGER DEFAULT 0;

-- From: service-catalog-service/V8__service_processing_time.sql

ALTER TABLE services ADD COLUMN IF NOT EXISTS processing_during INTEGER DEFAULT 0;
ALTER TABLE services ADD COLUMN IF NOT EXISTS processing_after  INTEGER DEFAULT 0;

-- From: staff-service/V1__init.sql

    name VARCHAR(255) NOT NULL,
    email VARCHAR(255),
    phone VARCHAR(50),
    position VARCHAR(100),
    avatar_url TEXT,
    bio TEXT,
    is_active BOOLEAN DEFAULT true,
    created_at TIMESTAMP DEFAULT NOW(),
    updated_at TIMESTAMP DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS staff_working_hours (
    id BIGSERIAL PRIMARY KEY,
    staff_id BIGINT NOT NULL REFERENCES staff(id) ON DELETE CASCADE,
    day_of_week VARCHAR(20) NOT NULL,  -- MONDAY, TUESDAY, etc.
    start_time TIME NOT NULL,
    end_time TIME NOT NULL,
    is_working BOOLEAN DEFAULT true,
    UNIQUE(staff_id, day_of_week)
);

CREATE INDEX IF NOT EXISTS idx_staff_business_id ON staff(business_id);
CREATE INDEX IF NOT EXISTS idx_staff_working_hours_staff_id ON staff_working_hours(staff_id);

-- From: staff-service/V2__add_shifts.sql

    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL,
    staff_id    BIGINT NOT NULL REFERENCES staff(id) ON DELETE CASCADE,
    shift_date  DATE NOT NULL,
    start_time  TIME NOT NULL,
    end_time    TIME NOT NULL,
    notes       TEXT,
    created_at  TIMESTAMP DEFAULT NOW(),
    updated_at  TIMESTAMP DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_shifts_business_id  ON shifts (business_id);
CREATE INDEX IF NOT EXISTS idx_shifts_staff_id     ON shifts (staff_id);
CREATE INDEX IF NOT EXISTS idx_shifts_shift_date   ON shifts (shift_date);

-- From: staff-service/V3__reconcile_staff_columns.sql

-- shared database. business-service/V1 also defines a `staff` table but only with
-- a minimal column set (id, business_id, name, position, is_active, created_at).
-- Because both services use CREATE TABLE IF NOT EXISTS, if business-service wins
-- the race the extra columns this service's entity needs are never created, and
-- staff-service then fails Hibernate schema validation ("missing column avatar_url")
-- and crash-loops.
--
-- These idempotent ALTERs guarantee the columns exist regardless of which service
-- created the table first.
ALTER TABLE staff ADD COLUMN IF NOT EXISTS email      VARCHAR(255);
ALTER TABLE staff ADD COLUMN IF NOT EXISTS phone      VARCHAR(50);
ALTER TABLE staff ADD COLUMN IF NOT EXISTS avatar_url TEXT;
ALTER TABLE staff ADD COLUMN IF NOT EXISTS bio        TEXT;
ALTER TABLE staff ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP DEFAULT NOW();

-- business-service/V1 declares business_id as INT; this service's entity maps it
-- to a Java Long (BIGINT). Align the type so Hibernate validation passes no matter
-- which service created the table.
ALTER TABLE staff ALTER COLUMN business_id TYPE BIGINT;

-- From: time-off-service/V1__init.sql

    staff_id BIGINT NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    start_time TIME,               -- null for full-day
    end_time TIME,                 -- null for full-day
    is_full_day BOOLEAN DEFAULT true,
    is_recurring BOOLEAN DEFAULT false,
    recurrence_pattern VARCHAR(20), -- WEEKLY, MONTHLY, etc.
    recurrence_end_date DATE,
    reason VARCHAR(255),
    is_approved BOOLEAN DEFAULT true,
    needs_manager_approval BOOLEAN DEFAULT false,
    approved_by BIGINT,
    approved_at TIMESTAMP,
    created_at TIMESTAMP DEFAULT NOW(),
    updated_at TIMESTAMP DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_time_off_staff_id ON time_off(staff_id);
CREATE INDEX IF NOT EXISTS idx_time_off_business_id ON time_off(business_id);
CREATE INDEX IF NOT EXISTS idx_time_off_dates ON time_off(staff_id, start_date, end_date);

