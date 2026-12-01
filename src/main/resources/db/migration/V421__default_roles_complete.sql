-- Granular permissions and complete default roles (ROLES-2026-12).
--
-- 1. New permission keys split the old coarse ones (TeamPermission.java). Every existing
--    non-owner role, custom ones included, gets exactly the new keys that keep what it could
--    already do, so nobody gains or loses access by this migration.
-- 2. Every salon has the preset roles Owner, Manager, Receptionist, Specialist (the default for
--    a new team member: own calendar only) and Cashier. Seeded roles carry system_key so the
--    apps translate their names; a salon's own roles (system_key NULL) are never renamed.

ALTER TABLE business_roles ADD COLUMN IF NOT EXISTS system_key VARCHAR(20);

UPDATE business_roles SET system_key = 'OWNER' WHERE is_owner AND system_key IS NULL;
UPDATE business_roles SET system_key = 'MANAGER'
 WHERE system_key IS NULL AND NOT is_owner AND name = 'Manager' AND description = 'Runs the salon day to day.';
UPDATE business_roles SET system_key = 'SPECIALIST'
 WHERE system_key IS NULL AND NOT is_owner AND name = 'Staff' AND description = 'Their own calendar and the till.';

CREATE UNIQUE INDEX IF NOT EXISTS uq_business_roles_system_key
    ON business_roles (business_id, system_key) WHERE system_key IS NOT NULL;

CREATE OR REPLACE FUNCTION pg_temp.add_perms(have TEXT[], extra TEXT[]) RETURNS TEXT[] AS $$
    SELECT ARRAY(SELECT DISTINCT unnest(have || extra) ORDER BY 1);
$$ LANGUAGE sql IMMUTABLE;

-- Own appointments were always open to every team member: the action keys keep that.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['BOOKINGS_CREATE','BOOKINGS_EDIT','BOOKINGS_CANCEL'])
 WHERE NOT is_owner;
-- A discount was part of ringing up a sale.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['SALES_DISCOUNT'])
 WHERE NOT is_owner AND 'TILL' = ANY (permissions);
-- Payroll was part of MONEY.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['PAYROLL'])
 WHERE NOT is_owner AND 'MONEY' = ANY (permissions);
-- Adding/inviting members and the looks feed / portfolios were part of TEAM.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['TEAM_INVITE','LOOKS_PUBLISH'])
 WHERE NOT is_owner AND 'TEAM' = ANY (permissions);
-- Suppliers and purchase orders sat with the catalogue.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['INVENTORY'])
 WHERE NOT is_owner AND 'CATALOG' = ANY (permissions);
-- Opening hours and booking rules were part of SETTINGS.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['HOURS','ONLINE_BOOKING'])
 WHERE NOT is_owner AND 'SETTINGS' = ANY (permissions);
-- Reporting a review went through the reviews permission.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['REVIEWS_REPORT'])
 WHERE NOT is_owner AND 'REVIEWS' = ANY (permissions);
-- The client export went through MARKETING.
UPDATE business_roles SET permissions = pg_temp.add_perms(permissions, ARRAY['CLIENTS_EXPORT'])
 WHERE NOT is_owner AND 'MARKETING' = ANY (permissions);

-- The seeded Manager is the full preset (everything but editing roles).
UPDATE business_roles
   SET permissions = ARRAY['CALENDAR_ALL','BOOKINGS_CREATE','BOOKINGS_EDIT','BOOKINGS_CANCEL','BOOKINGS_ALL','BOOKING_OVERRIDE',
                           'TILL','SALES_DISCOUNT','SALES_VOID','REFUNDS','SALES_VIEW','ANALYTICS','MONEY','PAYROLL',
                           'CLIENTS_VIEW','CLIENTS_MANAGE','CLIENTS_BLOCK','CLIENTS_EXPORT','MARKETING','REVIEWS','REVIEWS_REPORT',
                           'LOOKS_PUBLISH','CATALOG','INVENTORY','TEAM','TEAM_INVITE','SETTINGS','HOURS','ONLINE_BOOKING'],
       updated_at = NOW()
 WHERE system_key = 'MANAGER';

-- The seeded "Staff" becomes "Specialist"; its permissions (after the expansion above) are
-- already the Specialist preset. Skipped where the salon has its own role called Specialist.
UPDATE business_roles r
   SET name = 'Specialist', description = 'Their own calendar, their clients and the till.', updated_at = NOW()
 WHERE r.system_key = 'SPECIALIST' AND r.name = 'Staff'
   AND NOT EXISTS (SELECT 1 FROM business_roles o
                    WHERE o.business_id = r.business_id AND o.id <> r.id AND LOWER(o.name) = 'specialist');

CREATE OR REPLACE FUNCTION seed_business_roles(b BIGINT) RETURNS VOID AS $$
BEGIN
    INSERT INTO business_roles (business_id, name, description, permissions, is_owner, system_key)
    VALUES (b, 'Owner', 'The salon''s owner. Everything, always.', '{}', TRUE, 'OWNER')
    ON CONFLICT DO NOTHING;

    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Manager', 'Runs the salon day to day.',
            ARRAY['CALENDAR_ALL','BOOKINGS_CREATE','BOOKINGS_EDIT','BOOKINGS_CANCEL','BOOKINGS_ALL','BOOKING_OVERRIDE',
                  'TILL','SALES_DISCOUNT','SALES_VOID','REFUNDS','SALES_VIEW','ANALYTICS','MONEY','PAYROLL',
                  'CLIENTS_VIEW','CLIENTS_MANAGE','CLIENTS_BLOCK','CLIENTS_EXPORT','MARKETING','REVIEWS','REVIEWS_REPORT',
                  'LOOKS_PUBLISH','CATALOG','INVENTORY','TEAM','TEAM_INVITE','SETTINGS','HOURS','ONLINE_BOOKING'],
            'MANAGER')
    ON CONFLICT DO NOTHING;

    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Receptionist', 'The front desk: everyone''s calendar, bookings, clients and the till.',
            ARRAY['CALENDAR_ALL','BOOKINGS_CREATE','BOOKINGS_EDIT','BOOKINGS_CANCEL','BOOKINGS_ALL','BOOKING_OVERRIDE',
                  'TILL','SALES_DISCOUNT','SALES_VIEW','CLIENTS_VIEW','CLIENTS_MANAGE','REVIEWS'],
            'RECEPTIONIST')
    ON CONFLICT DO NOTHING;

    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Specialist', 'Their own calendar, their clients and the till.',
            ARRAY['BOOKINGS_CREATE','BOOKINGS_EDIT','BOOKINGS_CANCEL','TILL','SALES_DISCOUNT','CLIENTS_VIEW','CLIENTS_MANAGE'],
            'SPECIALIST')
    ON CONFLICT DO NOTHING;

    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Cashier', 'Takes payments and sees the day''s sales.',
            ARRAY['CALENDAR_ALL','TILL','SALES_DISCOUNT','SALES_VOID','SALES_VIEW','CLIENTS_VIEW'], 'CASHIER')
    ON CONFLICT DO NOTHING;

    -- A new team member gets Specialist unless the salon already chose another default.
    UPDATE business_roles SET is_default = TRUE
     WHERE business_id = b AND system_key = 'SPECIALIST'
       AND NOT EXISTS (SELECT 1 FROM business_roles WHERE business_id = b AND is_default);
END;
$$ LANGUAGE plpgsql;

-- Existing salons get the two new presets. Nothing else is added back: a seeded role the
-- owner deleted stays deleted, and existing roles keep their (expanded) permissions.
INSERT INTO business_roles (business_id, name, description, permissions, system_key)
SELECT id, 'Receptionist', 'The front desk: everyone''s calendar, bookings, clients and the till.',
       ARRAY['CALENDAR_ALL','BOOKINGS_CREATE','BOOKINGS_EDIT','BOOKINGS_CANCEL','BOOKINGS_ALL','BOOKING_OVERRIDE',
             'TILL','SALES_DISCOUNT','SALES_VIEW','CLIENTS_VIEW','CLIENTS_MANAGE','REVIEWS'],
       'RECEPTIONIST'
  FROM businesses
ON CONFLICT DO NOTHING;

INSERT INTO business_roles (business_id, name, description, permissions, system_key)
SELECT id, 'Cashier', 'Takes payments and sees the day''s sales.',
       ARRAY['CALENDAR_ALL','TILL','SALES_DISCOUNT','SALES_VOID','SALES_VIEW','CLIENTS_VIEW'], 'CASHIER'
  FROM businesses
ON CONFLICT DO NOTHING;
