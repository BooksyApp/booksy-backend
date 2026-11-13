-- Roles a salon defines for its team, each with a set of permissions. The Owner role is
-- built in (the salon's creator, everything, cannot be edited or deleted); Manager and
-- Staff are starting templates the owner can change or remove.

CREATE TABLE IF NOT EXISTS business_roles (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name        VARCHAR(60)  NOT NULL,
    description VARCHAR(255),
    permissions TEXT[]       NOT NULL DEFAULT '{}',
    is_owner    BOOLEAN      NOT NULL DEFAULT FALSE,
    is_default  BOOLEAN      NOT NULL DEFAULT FALSE,   -- given to a new team member
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_business_roles_name ON business_roles (business_id, LOWER(name));
CREATE UNIQUE INDEX IF NOT EXISTS uq_business_roles_owner ON business_roles (business_id) WHERE is_owner;
CREATE UNIQUE INDEX IF NOT EXISTS uq_business_roles_default ON business_roles (business_id) WHERE is_default;

ALTER TABLE staff ADD COLUMN IF NOT EXISTS role_id BIGINT REFERENCES business_roles (id);
CREATE INDEX IF NOT EXISTS idx_staff_role ON staff (role_id);

CREATE OR REPLACE FUNCTION seed_business_roles(b BIGINT) RETURNS VOID AS $$
BEGIN
    INSERT INTO business_roles (business_id, name, description, permissions, is_owner)
    VALUES (b, 'Owner', 'The salon''s owner. Everything, always.', '{}', TRUE)
    ON CONFLICT DO NOTHING;
    INSERT INTO business_roles (business_id, name, description, permissions)
    VALUES (b, 'Manager', 'Runs the salon day to day.',
            ARRAY['CALENDAR_ALL','BOOKINGS_ALL','TILL','REFUNDS','SALES_VIEW','CLIENTS_VIEW','CLIENTS_MANAGE',
                  'ANALYTICS','MONEY','CATALOG','TEAM','MARKETING','REVIEWS','SETTINGS'])
    ON CONFLICT DO NOTHING;
    INSERT INTO business_roles (business_id, name, description, permissions, is_default)
    VALUES (b, 'Staff', 'Their own calendar and the till.', ARRAY['TILL','CLIENTS_VIEW','CLIENTS_MANAGE'], TRUE)
    ON CONFLICT DO NOTHING;
END;
$$ LANGUAGE plpgsql;

SELECT seed_business_roles(id) FROM businesses;

CREATE OR REPLACE FUNCTION trg_business_seed_roles() RETURNS TRIGGER AS $$
BEGIN
    PERFORM seed_business_roles(NEW.id);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS business_seed_roles ON businesses;
CREATE TRIGGER business_seed_roles AFTER INSERT ON businesses
    FOR EACH ROW EXECUTE FUNCTION trg_business_seed_roles();

-- Existing team members keep what their old role tier meant.
UPDATE staff s SET role_id = r.id
FROM business_roles r
WHERE s.role_id IS NULL AND r.business_id = s.business_id
  AND ((UPPER(COALESCE(s.role, 'STAFF')) = 'OWNER' AND r.is_owner)
    OR (UPPER(COALESCE(s.role, 'STAFF')) = 'MANAGER' AND r.name = 'Manager')
    OR (UPPER(COALESCE(s.role, 'STAFF')) NOT IN ('OWNER', 'MANAGER') AND r.is_default));

-- A team member added without a role gets the salon's default one.
CREATE OR REPLACE FUNCTION trg_staff_default_role() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.role_id IS NULL THEN
        SELECT id INTO NEW.role_id FROM business_roles WHERE business_id = NEW.business_id
        ORDER BY (CASE WHEN UPPER(COALESCE(NEW.role, '')) = 'OWNER' AND is_owner THEN 0
                       WHEN UPPER(COALESCE(NEW.role, '')) = 'MANAGER' AND name = 'Manager' THEN 0
                       WHEN is_default THEN 1 ELSE 2 END), id
        LIMIT 1;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS staff_default_role ON staff;
CREATE TRIGGER staff_default_role BEFORE INSERT ON staff
    FOR EACH ROW EXECUTE FUNCTION trg_staff_default_role();
