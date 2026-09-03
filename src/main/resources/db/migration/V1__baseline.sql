-- Consolidated Flyway baseline for booksy_platform.
--
-- Replaces the 21 legacy per-service migrations under db/legacy-migrations/*. Those
-- scripts, run in a single shared database, raced on three CREATE-TABLE-IF-NOT-EXISTS
-- definitions of `services` (booking-service INT, business-service INT, service-catalog
-- BIGINT) and two of `categories`/`staff`; whichever won left the schema disagreeing
-- with the JPA model. This file is the single authoritative schema: every table the
-- @Entity model maps is created once with the column types Hibernate `ddl-auto=validate`
-- expects (all *_id columns that map to a Java Long are BIGINT), and the non-entity
-- tables the raw-JDBC code paths use are created alongside them.

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- ─────────────────────────────────────────────────────────────────────────────
-- auth
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE users (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(255) UNIQUE NOT NULL,
    password_hash  VARCHAR(255)        NOT NULL,
    first_name     VARCHAR(100),
    last_name      VARCHAR(100),
    phone          VARCHAR(50),
    role           VARCHAR(50)  NOT NULL DEFAULT 'BUSINESS_OWNER',
    is_active      BOOLEAN      DEFAULT true,
    email_verified BOOLEAN      DEFAULT false,
    created_at     TIMESTAMP    DEFAULT NOW(),
    updated_at     TIMESTAMP    DEFAULT NOW()
);

CREATE TABLE refresh_tokens (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token      VARCHAR(512) UNIQUE NOT NULL,
    expires_at TIMESTAMP    NOT NULL,
    created_at TIMESTAMP    DEFAULT NOW()
);

CREATE INDEX idx_users_email            ON users (email);
CREATE INDEX idx_refresh_tokens_token   ON refresh_tokens (token);
CREATE INDEX idx_refresh_tokens_user_id ON refresh_tokens (user_id);

-- ─────────────────────────────────────────────────────────────────────────────
-- business / catalog
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE businesses (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(255),
    address     TEXT,
    latitude    DOUBLE PRECISION,
    longitude   DOUBLE PRECISION,
    description TEXT,
    phone       VARCHAR(50),
    website     VARCHAR(255),
    category    VARCHAR(100),
    status      VARCHAR(20) DEFAULT 'ACTIVE',
    owner_id    BIGINT,
    created_at  TIMESTAMP   DEFAULT NOW()
);

CREATE TABLE categories (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL,
    name        VARCHAR(255) NOT NULL,
    description TEXT,
    created_at  TIMESTAMP DEFAULT NOW()
);

-- Authoritative `services` definition — matches catalog.model.ServiceEntity.
CREATE TABLE services (
    id                  BIGSERIAL PRIMARY KEY,
    business_id         BIGINT       NOT NULL,
    category_id         BIGINT REFERENCES categories (id) ON DELETE SET NULL,
    name                VARCHAR(255) NOT NULL,
    description         TEXT,
    duration            INTEGER      NOT NULL DEFAULT 60,
    price               DECIMAL(10, 2),
    service_type        VARCHAR(50)  DEFAULT 'standard',
    color               VARCHAR(50),
    price_type          VARCHAR(20)  DEFAULT 'FIXED',
    is_active           BOOLEAN      DEFAULT true,
    is_visible          BOOLEAN      DEFAULT true,
    mobile_service      BOOLEAN      DEFAULT false,
    virtual_appointment BOOLEAN      DEFAULT false,
    booking_interval    INTEGER      DEFAULT 0,
    padding_before      INTEGER      DEFAULT 0,
    padding_after       INTEGER      DEFAULT 0,
    processing_during   INTEGER      DEFAULT 0,
    processing_after    INTEGER      DEFAULT 0,
    created_at          TIMESTAMP    DEFAULT NOW(),
    updated_at          TIMESTAMP    DEFAULT NOW(),
    CONSTRAINT chk_service_price_non_negative CHECK (price >= 0 OR price IS NULL)
);

CREATE TABLE addons (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL,
    name        VARCHAR(255) NOT NULL,
    description TEXT,
    price       DECIMAL(10, 2),
    price_type  VARCHAR(20)  DEFAULT 'FIXED',
    color       VARCHAR(50),
    is_active   BOOLEAN      DEFAULT true,
    is_visible  BOOLEAN      DEFAULT true,
    created_at  TIMESTAMP    DEFAULT NOW(),
    updated_at  TIMESTAMP    DEFAULT NOW()
);

CREATE TABLE quick_sale_items (
    id               BIGSERIAL PRIMARY KEY,
    business_id      BIGINT NOT NULL,
    service_id       BIGINT NOT NULL,
    service_name     VARCHAR(255),
    service_type     VARCHAR(50) DEFAULT 'SERVICE',
    duration_minutes INTEGER,
    price            DECIMAL(10, 2),
    price_type       VARCHAR(20) DEFAULT 'FIXED',
    color            VARCHAR(50),
    display_order    INTEGER     DEFAULT 0,
    created_at       TIMESTAMP   DEFAULT NOW()
);

CREATE TABLE reviews (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    user_id     BIGINT,
    rating      INTEGER,
    comment     TEXT,
    created_at  TIMESTAMP DEFAULT NOW()
);

CREATE INDEX idx_businesses_status       ON businesses (status);
CREATE INDEX idx_businesses_owner_id     ON businesses (owner_id);
CREATE INDEX idx_categories_business_id  ON categories (business_id);
CREATE INDEX idx_services_business_id    ON services (business_id);
CREATE INDEX idx_addons_business_id      ON addons (business_id);
CREATE INDEX idx_quick_sale_items_biz    ON quick_sale_items (business_id);
CREATE INDEX idx_reviews_business_id     ON reviews (business_id);
CREATE INDEX idx_reviews_user_id         ON reviews (user_id);

-- ─────────────────────────────────────────────────────────────────────────────
-- staff
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE staff (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL,
    name        VARCHAR(255) NOT NULL,
    email       VARCHAR(255),
    phone       VARCHAR(50),
    position    VARCHAR(100),
    avatar_url  TEXT,
    bio         TEXT,
    is_active   BOOLEAN   DEFAULT true,
    created_at  TIMESTAMP DEFAULT NOW(),
    updated_at  TIMESTAMP DEFAULT NOW()
);

CREATE TABLE staff_working_hours (
    id          BIGSERIAL PRIMARY KEY,
    staff_id    BIGINT       NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    day_of_week VARCHAR(20)  NOT NULL,
    start_time  TIME         NOT NULL,
    end_time    TIME         NOT NULL,
    is_working  BOOLEAN      DEFAULT true,
    UNIQUE (staff_id, day_of_week)
);

CREATE TABLE service_staff_assignments (
    id         BIGSERIAL PRIMARY KEY,
    service_id BIGINT NOT NULL REFERENCES services (id) ON DELETE CASCADE,
    staff_id   BIGINT NOT NULL,
    created_at TIMESTAMP DEFAULT NOW(),
    UNIQUE (service_id, staff_id)
);

CREATE TABLE shifts (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL,
    staff_id    BIGINT NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    shift_date  DATE   NOT NULL,
    start_time  TIME   NOT NULL,
    end_time    TIME   NOT NULL,
    notes       TEXT,
    created_at  TIMESTAMP DEFAULT NOW(),
    updated_at  TIMESTAMP DEFAULT NOW()
);

CREATE INDEX idx_staff_business_id            ON staff (business_id);
CREATE INDEX idx_staff_working_hours_staff_id ON staff_working_hours (staff_id);
CREATE INDEX idx_service_staff_service_id     ON service_staff_assignments (service_id);
CREATE INDEX idx_service_staff_staff_id       ON service_staff_assignments (staff_id);
CREATE INDEX idx_shifts_business_id           ON shifts (business_id);
CREATE INDEX idx_shifts_staff_id             ON shifts (staff_id);
CREATE INDEX idx_shifts_shift_date          ON shifts (shift_date);

-- ─────────────────────────────────────────────────────────────────────────────
-- business hours
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE business_hours (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL,
    day_of_week VARCHAR(20)  NOT NULL,
    start_time  TIME,
    end_time    TIME,
    is_enabled  BOOLEAN   DEFAULT true,
    created_at  TIMESTAMP DEFAULT NOW(),
    updated_at  TIMESTAMP DEFAULT NOW(),
    UNIQUE (business_id, day_of_week)
);

CREATE INDEX idx_business_hours_business_id ON business_hours (business_id);

-- ─────────────────────────────────────────────────────────────────────────────
-- booking: appointments, clients, sales
-- appointments.business_id/staff_id/service_id map to Java `int` -> INTEGER.
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE appointments (
    id               BIGSERIAL PRIMARY KEY,
    business_id      INTEGER,
    staff_id         INTEGER,
    client_id        INTEGER,
    service_id       INTEGER,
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
    timezone         VARCHAR(50) DEFAULT 'UTC',
    idempotency_key  VARCHAR(100),
    created_at       TIMESTAMP DEFAULT NOW(),
    updated_at       TIMESTAMP DEFAULT NOW(),
    CONSTRAINT chk_appointment_status CHECK (status IN ('PENDING','CONFIRMED','COMPLETED','CANCELLED')),
    CONSTRAINT chk_payment_status CHECK (payment_status IN ('PENDING','PAID','REFUNDED','WAIVED') OR payment_status IS NULL),
    CONSTRAINT chk_time_order CHECK (start_time < end_time OR start_time IS NULL OR end_time IS NULL),
    CONSTRAINT uq_appointments_idempotency_key UNIQUE (idempotency_key)
);

CREATE TABLE clients (
    id                       BIGSERIAL PRIMARY KEY,
    business_id              INTEGER      NOT NULL,
    first_name               VARCHAR(100) NOT NULL,
    last_name                VARCHAR(100),
    email                    VARCHAR(255),
    phone                    VARCHAR(50),
    birthday                 DATE,
    gender                   VARCHAR(20),
    address                  TEXT,
    city                     VARCHAR(100),
    state                    VARCHAR(100),
    zip_code                 VARCHAR(20),
    country                  VARCHAR(100),
    notes                    TEXT,
    avatar_url               VARCHAR(500),
    preferred_language       VARCHAR(20),
    preferred_contact_method VARCHAR(50),
    status                   VARCHAR(20) DEFAULT 'ACTIVE',
    allow_marketing_emails   BOOLEAN,
    allow_sms_notifications  BOOLEAN,
    created_at               TIMESTAMP DEFAULT NOW(),
    updated_at               TIMESTAMP DEFAULT NOW()
);

CREATE TABLE sales (
    id                BIGSERIAL PRIMARY KEY,
    business_id       INTEGER       NOT NULL,
    staff_id          INTEGER,
    client_id         INTEGER,
    appointment_id    BIGINT REFERENCES appointments (id) ON DELETE SET NULL,
    client_name       VARCHAR(255),
    client_phone      VARCHAR(50),
    client_email      VARCHAR(255),
    sale_date         DATE          NOT NULL DEFAULT CURRENT_DATE,
    sale_time         TIME          NOT NULL DEFAULT CURRENT_TIME,
    subtotal          DECIMAL(10, 2) NOT NULL DEFAULT 0,
    discount_amount   DECIMAL(10, 2) DEFAULT 0,
    discount_percent  DECIMAL(5, 2)  DEFAULT 0,
    tip_amount        DECIMAL(10, 2) DEFAULT 0,
    tip_percent       DECIMAL(5, 2)  DEFAULT 0,
    total             DECIMAL(10, 2) NOT NULL DEFAULT 0,
    payment_method    VARCHAR(50)   DEFAULT 'CASH',
    payment_amount    DECIMAL(10, 2) DEFAULT 0,
    change_amount     DECIMAL(10, 2) DEFAULT 0,
    split_cash_amount DECIMAL(10, 2),
    split_card_amount DECIMAL(10, 2),
    status            VARCHAR(20)   DEFAULT 'COMPLETED',
    notes             TEXT,
    bill_number       VARCHAR(50),
    bill_id           VARCHAR(100),
    created_at        TIMESTAMP     DEFAULT NOW(),
    updated_at        TIMESTAMP     DEFAULT NOW(),
    CONSTRAINT chk_sale_total_non_negative CHECK (total >= 0),
    CONSTRAINT chk_discount_not_exceed_subtotal CHECK (discount_amount <= subtotal OR discount_amount IS NULL)
);

CREATE TABLE sale_items (
    id           BIGSERIAL PRIMARY KEY,
    sale_id      BIGINT NOT NULL REFERENCES sales (id) ON DELETE CASCADE,
    service_id   INTEGER,
    service_name VARCHAR(255),
    service_type VARCHAR(50),
    quantity     INTEGER DEFAULT 1,
    unit_price   DECIMAL(10, 2),
    total_price  DECIMAL(10, 2),
    duration     VARCHAR(50),
    notes        TEXT
);

CREATE INDEX idx_appointments_business_id      ON appointments (business_id);
CREATE INDEX idx_appointments_staff_id         ON appointments (staff_id);
CREATE INDEX idx_appointments_appointment_date ON appointments (appointment_date);
CREATE INDEX idx_appointments_status           ON appointments (status);
CREATE INDEX idx_appointments_staff_date_times ON appointments (staff_id, appointment_date, start_time, end_time)
    WHERE status <> 'CANCELLED';
CREATE INDEX idx_sales_business_id      ON sales (business_id);
CREATE INDEX idx_sales_sale_date        ON sales (sale_date);
CREATE INDEX idx_sales_staff_id         ON sales (staff_id);
CREATE INDEX idx_sales_appointment_id   ON sales (appointment_id);
CREATE INDEX idx_sale_items_sale_id     ON sale_items (sale_id);
CREATE INDEX idx_clients_business_id    ON clients (business_id);
CREATE INDEX idx_clients_email          ON clients (email);

-- No two non-cancelled appointments for the same staff may overlap on a date.
-- '[)' = half-open, so back-to-back bookings (10:00-11:00, 11:00-12:00) are allowed.
ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status <> 'CANCELLED' AND start_time IS NOT NULL AND end_time IS NOT NULL);

-- ─────────────────────────────────────────────────────────────────────────────
-- time off
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE time_off (
    id                     BIGSERIAL PRIMARY KEY,
    business_id            BIGINT,
    staff_id               BIGINT NOT NULL,
    start_date             DATE   NOT NULL,
    end_date               DATE   NOT NULL,
    start_time             TIME,
    end_time               TIME,
    is_full_day            BOOLEAN DEFAULT true,
    is_recurring           BOOLEAN DEFAULT false,
    recurrence_pattern     VARCHAR(20),
    recurrence_end_date    DATE,
    reason                 VARCHAR(255),
    is_approved            BOOLEAN DEFAULT true,
    needs_manager_approval BOOLEAN DEFAULT false,
    approved_by            BIGINT,
    approved_at            TIMESTAMP,
    created_at             TIMESTAMP DEFAULT NOW(),
    updated_at             TIMESTAMP DEFAULT NOW()
);

CREATE INDEX idx_time_off_staff_id    ON time_off (staff_id);
CREATE INDEX idx_time_off_business_id ON time_off (business_id);
CREATE INDEX idx_time_off_dates       ON time_off (staff_id, start_date, end_date);

-- ─────────────────────────────────────────────────────────────────────────────
-- notification
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE notification_log (
    id              BIGSERIAL PRIMARY KEY,
    booking_id      BIGINT,
    recipient_email VARCHAR(255),
    recipient_phone VARCHAR(50),
    type            VARCHAR(50) NOT NULL,
    status          VARCHAR(20) NOT NULL DEFAULT 'SENT',
    subject         VARCHAR(255),
    body            TEXT,
    error_message   TEXT,
    created_at      TIMESTAMP DEFAULT NOW()
);

CREATE INDEX idx_notification_log_booking_id ON notification_log (booking_id);

-- ─────────────────────────────────────────────────────────────────────────────
-- invitations
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE invitations (
    id            BIGSERIAL PRIMARY KEY,
    business_id   BIGINT      NOT NULL,
    client_email  VARCHAR(255),
    client_name   VARCHAR(255),
    referral_code VARCHAR(100) UNIQUE,
    status        VARCHAR(20) DEFAULT 'PENDING',
    invited_by    BIGINT,
    message       TEXT,
    created_at    TIMESTAMP   DEFAULT NOW(),
    expires_at    TIMESTAMP,
    sent_at       TIMESTAMP,
    accepted_at   TIMESTAMP
);

CREATE INDEX idx_invitations_business_id   ON invitations (business_id);
CREATE INDEX idx_invitations_referral_code ON invitations (referral_code);
CREATE INDEX idx_invitations_email         ON invitations (client_email);

-- ─────────────────────────────────────────────────────────────────────────────
-- payment: commission rules & calculated commissions
-- (also created defensively at runtime by CommissionController#ensureSchema)
-- ─────────────────────────────────────────────────────────────────────────────
CREATE TABLE commission_rules (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT        NOT NULL,
    staff_id    BIGINT,
    service_id  BIGINT,
    category_id BIGINT,
    category    VARCHAR(50)   NOT NULL DEFAULT 'DEFAULT',
    type        VARCHAR(20)   NOT NULL DEFAULT 'PERCENTAGE',
    value       DECIMAL(10, 2) NOT NULL DEFAULT 0,
    description VARCHAR(255),
    is_active   BOOLEAN       DEFAULT true,
    created_at  TIMESTAMP     DEFAULT NOW(),
    updated_at  TIMESTAMP     DEFAULT NOW()
);

CREATE TABLE commissions (
    id                BIGSERIAL PRIMARY KEY,
    business_id       BIGINT        NOT NULL,
    staff_id          BIGINT        NOT NULL,
    appointment_id    BIGINT,
    service_id        BIGINT,
    sale_id           BIGINT,
    category          VARCHAR(50)   NOT NULL DEFAULT 'SERVICES',
    sale_amount       DECIMAL(10, 2) NOT NULL DEFAULT 0,
    commission_amount DECIMAL(10, 2) NOT NULL DEFAULT 0,
    status            VARCHAR(20)   DEFAULT 'PENDING',
    commission_date   DATE,
    payment_id        BIGINT,
    notes             TEXT,
    created_at        TIMESTAMP     DEFAULT NOW(),
    updated_at        TIMESTAMP     DEFAULT NOW()
);

CREATE INDEX idx_commission_rules_business_id ON commission_rules (business_id);
CREATE INDEX idx_commission_rules_staff_id    ON commission_rules (staff_id);
CREATE INDEX idx_commissions_business_staff   ON commissions (business_id, staff_id);
CREATE INDEX idx_commissions_appointment_id   ON commissions (appointment_id);
