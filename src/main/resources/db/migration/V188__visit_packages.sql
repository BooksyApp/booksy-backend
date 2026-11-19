-- FG-W3-01: a "package" service is made of ordered steps (several specialists in one visit,
-- bridal / group packages). The package is an ordinary row in services; this marks it and lists
-- its steps. Booking it creates one visit (visit_id) with a child appointment per step and
-- person, so calendar, reminders, reports and cancellation keep working on appointments.
CREATE TABLE IF NOT EXISTS visit_packages (
    service_id     BIGINT PRIMARY KEY REFERENCES services (id) ON DELETE CASCADE,
    max_party_size INT    NOT NULL DEFAULT 1,
    CONSTRAINT chk_package_party CHECK (max_party_size BETWEEN 1 AND 6)
);

CREATE TABLE IF NOT EXISTS visit_package_steps (
    id                 BIGSERIAL PRIMARY KEY,
    package_service_id BIGINT  NOT NULL REFERENCES services (id) ON DELETE CASCADE,
    position           INT     NOT NULL,
    step_service_id    BIGINT  NOT NULL REFERENCES services (id),
    staff_id           BIGINT,                          -- required specialist; NULL = anyone with the skill
    parallel           BOOLEAN NOT NULL DEFAULT FALSE,  -- runs alongside the previous step
    UNIQUE (package_service_id, position)
);
CREATE INDEX IF NOT EXISTS idx_visit_package_steps_pkg ON visit_package_steps (package_service_id);

-- Segment markers on appointments. package_lead = the one segment that carries the customer's
-- confirmation and reminder (once per visit).
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS package_service_id BIGINT;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS package_step       INT;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS package_party      INT;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS package_lead       BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS guest_name         VARCHAR(255);
