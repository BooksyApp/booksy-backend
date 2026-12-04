-- Three default roles per salon (ROLES-2026-12-04): Owner, Administrator, Specialist.
--
-- Founder decision: a salon only needs these; Receptionist and Cashier are gone. The system
-- keys stay OWNER / MANAGER / SPECIALIST (the apps translate names by system_key); MANAGER is now
-- shown as "Administrator".
--
-- DESTRUCTIVE BY DESIGN: the live data is test data and the founder is about to reset it, so
-- for EVERY existing salon the seeded Manager and Specialist roles have their permissions
-- REPLACED with the sets below (any edits a salon made to them are overwritten). Staff on the
-- seeded Receptionist or Cashier role are moved to that salon's Administrator role first, then
-- those two roles are deleted. A salon's own roles (system_key NULL) are never touched.
-- Idempotent: re-running changes nothing further.

CREATE OR REPLACE FUNCTION seed_business_roles(b BIGINT) RETURNS VOID AS $$
BEGIN
    INSERT INTO business_roles (business_id, name, description, permissions, is_owner, system_key)
    VALUES (b, 'Owner', 'The salon''s owner. Everything, always.', '{}', TRUE, 'OWNER')
    ON CONFLICT DO NOTHING;

    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Administrator', 'Runs the salon day to day. Not the owner: no money, payroll or team and settings changes.',
        ARRAY[
            'booking.cancel', 'booking.complete', 'booking.confirm', 'booking.conflict_override',
            'booking.create', 'booking.edit', 'booking.manage_all', 'booking.move', 'booking.no_show',
            'booking.reminders', 'booking.slot_discounts', 'business.closures', 'business.photos',
            'calendar.sync', 'calendar.view_all', 'calendar.view_own', 'campaign.view', 'cash_drawer.close',
            'cash_drawer.history', 'cash_drawer.move', 'cash_drawer.open', 'cash_drawer.view', 'client.balance',
            'client.block', 'client.create', 'client.invite', 'client.notes', 'client.photos', 'client.tags',
            'client.view', 'giftcard.redeem', 'giftcard.sell', 'giftcard.view', 'loyalty.enroll',
            'loyalty.redeem', 'loyalty.stamp', 'loyalty.view', 'membership.freeze', 'membership.members',
            'message.read', 'message.report', 'message.send', 'package.sell', 'package.view',
            'payment_link.create', 'product.view', 'promo.view', 'report.bookings', 'report.dashboard',
            'review.reply', 'review.reports_view', 'review_request.send', 'role.view', 'rota.manage',
            'sale.create', 'sale.discount', 'sale.view', 'service.assign_staff', 'service.create',
            'service.edit', 'shop_order.handle', 'shop_order.view', 'staff.invite', 'staff.schedule',
            'stock.view', 'story.create', 'timeoff.approve', 'timeoff.manage', 'timeoff.request',
            'timeoff.view', 'timesheet.clock', 'timesheet.view', 'waitlist.manage', 'waitlist.offer',
            'waitlist.view'],
        'MANAGER')
    ON CONFLICT DO NOTHING;

    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Specialist', 'Their own calendar, their clients and their own sales.',
        ARRAY[
            'booking.cancel', 'booking.complete', 'booking.confirm', 'booking.create', 'booking.edit',
            'booking.move', 'booking.no_show', 'calendar.sync', 'calendar.view_own', 'client.create',
            'client.notes', 'client.photos', 'client.tags', 'client.view', 'commission.view', 'giftcard.redeem',
            'look.create', 'look.edit', 'loyalty.stamp', 'loyalty.view', 'membership.members', 'message.read',
            'message.report', 'message.send', 'package.view', 'portfolio.manage', 'product.view', 'role.view',
            'sale.create', 'sale.discount', 'shop_order.view', 'stock.view', 'timeoff.request', 'timeoff.view',
            'timesheet.clock', 'tip.view', 'waitlist.view'],
        'SPECIALIST')
    ON CONFLICT DO NOTHING;

    -- A new team member gets Specialist unless the salon already chose another default.
    UPDATE business_roles SET is_default = TRUE
     WHERE business_id = b AND system_key = 'SPECIALIST'
       AND NOT EXISTS (SELECT 1 FROM business_roles WHERE business_id = b AND is_default);
END;
$$ LANGUAGE plpgsql;

-- 1. Salons that lost their Manager or Specialist get them back (no-op for the rest).
SELECT seed_business_roles(id) FROM businesses;

-- 2. Receptionist / Cashier staff -> the salon's Administrator role.
UPDATE staff s
   SET role_id = adm.id, updated_at = NOW()
  FROM business_roles old, business_roles adm
 WHERE s.role_id = old.id
   AND old.system_key IN ('RECEPTIONIST', 'CASHIER')
   AND adm.business_id = old.business_id AND adm.system_key = 'MANAGER';

-- 3. A deleted default would leave new members without a role: fall back to Specialist.
DELETE FROM business_roles WHERE system_key IN ('RECEPTIONIST', 'CASHIER')
   AND NOT EXISTS (SELECT 1 FROM staff s WHERE s.role_id = business_roles.id);

UPDATE business_roles SET is_default = TRUE
 WHERE system_key = 'SPECIALIST'
   AND NOT EXISTS (SELECT 1 FROM business_roles d WHERE d.business_id = business_roles.business_id AND d.is_default);

-- 4. Replace the Administrator and Specialist permissions in every salon.
UPDATE business_roles
   SET permissions = ARRAY[
            'booking.cancel', 'booking.complete', 'booking.confirm', 'booking.conflict_override',
            'booking.create', 'booking.edit', 'booking.manage_all', 'booking.move', 'booking.no_show',
            'booking.reminders', 'booking.slot_discounts', 'business.closures', 'business.photos',
            'calendar.sync', 'calendar.view_all', 'calendar.view_own', 'campaign.view', 'cash_drawer.close',
            'cash_drawer.history', 'cash_drawer.move', 'cash_drawer.open', 'cash_drawer.view', 'client.balance',
            'client.block', 'client.create', 'client.invite', 'client.notes', 'client.photos', 'client.tags',
            'client.view', 'giftcard.redeem', 'giftcard.sell', 'giftcard.view', 'loyalty.enroll',
            'loyalty.redeem', 'loyalty.stamp', 'loyalty.view', 'membership.freeze', 'membership.members',
            'message.read', 'message.report', 'message.send', 'package.sell', 'package.view',
            'payment_link.create', 'product.view', 'promo.view', 'report.bookings', 'report.dashboard',
            'review.reply', 'review.reports_view', 'review_request.send', 'role.view', 'rota.manage',
            'sale.create', 'sale.discount', 'sale.view', 'service.assign_staff', 'service.create',
            'service.edit', 'shop_order.handle', 'shop_order.view', 'staff.invite', 'staff.schedule',
            'stock.view', 'story.create', 'timeoff.approve', 'timeoff.manage', 'timeoff.request',
            'timeoff.view', 'timesheet.clock', 'timesheet.view', 'waitlist.manage', 'waitlist.offer',
            'waitlist.view'],
       description = 'Runs the salon day to day. Not the owner: no money, payroll or team and settings changes.',
       updated_at = NOW()
 WHERE system_key = 'MANAGER';

UPDATE business_roles r
   SET name = 'Administrator'
 WHERE r.system_key = 'MANAGER' AND r.name <> 'Administrator'
   AND NOT EXISTS (SELECT 1 FROM business_roles o
                    WHERE o.business_id = r.business_id AND o.id <> r.id AND LOWER(o.name) = 'administrator');

UPDATE business_roles
   SET permissions = ARRAY[
            'booking.cancel', 'booking.complete', 'booking.confirm', 'booking.create', 'booking.edit',
            'booking.move', 'booking.no_show', 'calendar.sync', 'calendar.view_own', 'client.create',
            'client.notes', 'client.photos', 'client.tags', 'client.view', 'commission.view', 'giftcard.redeem',
            'look.create', 'look.edit', 'loyalty.stamp', 'loyalty.view', 'membership.members', 'message.read',
            'message.report', 'message.send', 'package.view', 'portfolio.manage', 'product.view', 'role.view',
            'sale.create', 'sale.discount', 'shop_order.view', 'stock.view', 'timeoff.request', 'timeoff.view',
            'timesheet.clock', 'tip.view', 'waitlist.view'],
       description = 'Their own calendar, their clients and their own sales.',
       updated_at = NOW()
 WHERE system_key = 'SPECIALIST';
