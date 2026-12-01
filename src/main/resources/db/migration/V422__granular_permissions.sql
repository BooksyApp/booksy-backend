-- Granular permissions (PERMS-2026-12).
--
-- The 30 coarse keys of V421 become 183 granular keys ("booking.cancel", "client.export", ...)
-- in 20 modules (TeamPermission.java). Every existing non-owner role, custom ones included,
-- gets exactly the granular keys that keep what it could already do:
--   * BASE: what every team member could always do whatever their role (reads no rule named,
--     their own calendar link, own time off, clocking in);
--   * each old key -> its bundle (LegacyPermissions.BUNDLES, the same table as legacy_perm_map);
--   * booking.import only where the role held both BOOKINGS_ALL and BOOKINGS_CREATE.
-- Nobody gains or loses access (PermissionEquivalenceTest compares the old and new rules for
-- every salon route). The old keys are dropped from storage; the server still reads them as
-- their bundles when an older app saves a role with them.
--
-- seed_business_roles() now stores the presets as granular keys (RolePresets.java); new salons'
-- Manager and Receptionist also get the waitlist, which no role could be given before.
-- Existing salons' roles are not widened: the owner can add it on the Roles screen.

CREATE TEMP TABLE legacy_perm_map (old_key TEXT NOT NULL, new_key TEXT NOT NULL) ON COMMIT DROP;

INSERT INTO legacy_perm_map (old_key, new_key) VALUES
    ('CALENDAR_ALL','calendar.view_all'),
    ('BOOKINGS_CREATE','booking.create'),
    ('BOOKINGS_EDIT','booking.edit'),
    ('BOOKINGS_EDIT','booking.move'),
    ('BOOKINGS_EDIT','booking.confirm'),
    ('BOOKINGS_EDIT','booking.complete'),
    ('BOOKINGS_CANCEL','booking.cancel'),
    ('BOOKINGS_CANCEL','booking.no_show'),
    ('BOOKINGS_ALL','booking.manage_all'),
    ('BOOKINGS_ALL','booking.reminders'),
    ('BOOKINGS_ALL','booking.slot_discounts'),
    ('BOOKING_OVERRIDE','booking.conflict_override'),
    ('TILL','sale.create'),
    ('TILL','payment_link.create'),
    ('TILL','cash_drawer.view'),
    ('TILL','cash_drawer.open'),
    ('TILL','cash_drawer.move'),
    ('TILL','cash_drawer.close'),
    ('TILL','giftcard.sell'),
    ('TILL','giftcard.redeem'),
    ('TILL','shop_order.view'),
    ('TILL','shop_order.handle'),
    ('SALES_DISCOUNT','sale.discount'),
    ('SALES_VOID','sale.void'),
    ('REFUNDS','sale.refund'),
    ('SALES_VIEW','sale.view'),
    ('ANALYTICS','report.dashboard'),
    ('ANALYTICS','report.revenue'),
    ('ANALYTICS','report.bookings'),
    ('ANALYTICS','report.services'),
    ('ANALYTICS','report.clients'),
    ('ANALYTICS','report.team'),
    ('ANALYTICS','report.custom'),
    ('ANALYTICS','report.revenue_plan'),
    ('MONEY','finance.ledger'),
    ('MONEY','invoice.view'),
    ('MONEY','invoice.create'),
    ('MONEY','invoice.void'),
    ('MONEY','payout.view'),
    ('MONEY','payout.manage'),
    ('MONEY','wallet.view'),
    ('MONEY','deposit.view'),
    ('MONEY','deposit.forfeit'),
    ('MONEY','tip.view'),
    ('MONEY','tip.manage'),
    ('MONEY','tax.view'),
    ('MONEY','finance.settings'),
    ('MONEY','expense.view'),
    ('MONEY','expense.create'),
    ('MONEY','expense.edit'),
    ('MONEY','expense.delete'),
    ('MONEY','pnl.view'),
    ('MONEY','chair_rent.view'),
    ('MONEY','chair_rent.manage'),
    ('MONEY','cash_drawer.history'),
    ('MONEY','client.wallet_refund'),
    ('MONEY','commission.view'),
    ('MONEY','commission.rules'),
    ('MONEY','commission.cancel'),
    ('MONEY','commission.pay'),
    ('PAYROLL','payroll.view'),
    ('PAYROLL','payroll.run'),
    ('PAYROLL','payroll.approve'),
    ('PAYROLL','payroll.mark_paid'),
    ('PAYROLL','payroll.advances'),
    ('CLIENTS_VIEW','client.view'),
    ('CLIENTS_VIEW','message.read'),
    ('CLIENTS_VIEW','message.send'),
    ('CLIENTS_VIEW','message.report'),
    ('CLIENTS_VIEW','membership.members'),
    ('CLIENTS_MANAGE','client.create'),
    ('CLIENTS_MANAGE','client.edit'),
    ('CLIENTS_MANAGE','client.delete'),
    ('CLIENTS_MANAGE','client.erase'),
    ('CLIENTS_MANAGE','client.import'),
    ('CLIENTS_MANAGE','client.notes'),
    ('CLIENTS_MANAGE','client.photos'),
    ('CLIENTS_MANAGE','client.tags'),
    ('CLIENTS_MANAGE','client.fields'),
    ('CLIENTS_MANAGE','client.balance'),
    ('CLIENTS_BLOCK','client.block'),
    ('CLIENTS_EXPORT','client.export'),
    ('MARKETING','campaign.view'),
    ('MARKETING','campaign.create'),
    ('MARKETING','campaign.send'),
    ('MARKETING','automation.manage'),
    ('MARKETING','messaging.log'),
    ('MARKETING','promo.manage'),
    ('MARKETING','referral.view'),
    ('MARKETING','referral.manage'),
    ('MARKETING','review_request.send'),
    ('MARKETING','story.create'),
    ('MARKETING','story.delete'),
    ('MARKETING','loyalty.manage'),
    ('MARKETING','loyalty.enroll'),
    ('MARKETING','loyalty.stamp'),
    ('MARKETING','loyalty.redeem'),
    ('MARKETING','client.invite'),
    ('REVIEWS','review.reply'),
    ('REVIEWS','review.reports_view'),
    ('REVIEWS_REPORT','review.report'),
    ('LOOKS_PUBLISH','look.create'),
    ('LOOKS_PUBLISH','look.edit'),
    ('LOOKS_PUBLISH','look.delete'),
    ('LOOKS_PUBLISH','look.settings'),
    ('LOOKS_PUBLISH','portfolio.manage'),
    ('CATALOG','service.create'),
    ('CATALOG','service.edit'),
    ('CATALOG','service.delete'),
    ('CATALOG','service.price'),
    ('CATALOG','service.assign_staff'),
    ('CATALOG','service.products'),
    ('CATALOG','category.manage'),
    ('CATALOG','addon.manage'),
    ('CATALOG','combo.manage'),
    ('CATALOG','resource.manage'),
    ('CATALOG','quick_sale.manage'),
    ('CATALOG','package.manage'),
    ('CATALOG','package.sell'),
    ('CATALOG','membership.manage'),
    ('CATALOG','membership.freeze'),
    ('CATALOG','product.create'),
    ('CATALOG','product.edit'),
    ('CATALOG','product.delete'),
    ('CATALOG','product.online'),
    ('INVENTORY','stock.adjust'),
    ('INVENTORY','stock.count'),
    ('INVENTORY','stock.transfer'),
    ('INVENTORY','stock.locations'),
    ('INVENTORY','supplier.view'),
    ('INVENTORY','supplier.manage'),
    ('INVENTORY','purchase_order.view'),
    ('INVENTORY','purchase_order.manage'),
    ('INVENTORY','purchase_order.receive'),
    ('TEAM','staff.edit'),
    ('TEAM','staff.deactivate'),
    ('TEAM','staff.schedule'),
    ('TEAM','rota.manage'),
    ('TEAM','staff.targets'),
    ('TEAM','calendar.sync_all'),
    ('TEAM','timeoff.manage'),
    ('TEAM','timeoff.approve'),
    ('TEAM','timesheet.view'),
    ('TEAM','timesheet.edit'),
    ('TEAM_INVITE','staff.create'),
    ('TEAM_INVITE','staff.invite'),
    ('ROLES_MANAGE','role.edit'),
    ('ROLES_MANAGE','role.assign'),
    ('SETTINGS','business.profile'),
    ('SETTINGS','business.photos'),
    ('SETTINGS','business.notifications'),
    ('SETTINGS','business.consent_forms'),
    ('SETTINGS','business.google_review'),
    ('SETTINGS','business.audit_log'),
    ('SETTINGS','business.staff_assignment'),
    ('SETTINGS','loyalty.classic_card'),
    ('HOURS','business.hours'),
    ('HOURS','business.closures'),
    ('ONLINE_BOOKING','business.online_booking'),
    ('ONLINE_BOOKING','business.online_sales');

UPDATE business_roles r
   SET permissions = ARRAY(
           SELECT DISTINCT k FROM (
               SELECT unnest(ARRAY[
            'calendar.view_own','calendar.sync','waitlist.view','package.view','product.view','stock.view',
            'giftcard.view','timesheet.clock','promo.view','loyalty.view','role.view','timeoff.view',
            'timeoff.request']) AS k
               UNION ALL
               SELECT m.new_key FROM legacy_perm_map m WHERE m.old_key = ANY (COALESCE(r.permissions, '{}'))
               UNION ALL
               SELECT 'booking.import' WHERE 'BOOKINGS_ALL' = ANY (COALESCE(r.permissions, '{}'))
                                         AND 'BOOKINGS_CREATE' = ANY (COALESCE(r.permissions, '{}'))
               UNION ALL
               -- a key that is already granular (none before V422, but keep it if present)
               SELECT p FROM unnest(COALESCE(r.permissions, '{}')) AS p WHERE p LIKE '%.%'
           ) s ORDER BY k),
       updated_at = NOW()
 WHERE NOT r.is_owner;

CREATE OR REPLACE FUNCTION seed_business_roles(b BIGINT) RETURNS VOID AS $$
BEGIN
    INSERT INTO business_roles (business_id, name, description, permissions, is_owner, system_key)
    VALUES (b, 'Owner', 'The salon''s owner. Everything, always.', '{}', TRUE, 'OWNER')
    ON CONFLICT DO NOTHING;


    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Manager', 'Runs the salon day to day.',
        ARRAY[
            'addon.manage','automation.manage','booking.cancel','booking.complete','booking.confirm',
            'booking.conflict_override','booking.create','booking.edit','booking.import','booking.manage_all',
            'booking.move','booking.no_show','booking.reminders','booking.slot_discounts','business.audit_log',
            'business.closures','business.consent_forms','business.google_review','business.hours',
            'business.notifications','business.online_booking','business.online_sales','business.photos',
            'business.profile','business.staff_assignment','calendar.sync','calendar.sync_all',
            'calendar.view_all','calendar.view_own','campaign.create','campaign.send','campaign.view',
            'cash_drawer.close','cash_drawer.history','cash_drawer.move','cash_drawer.open','cash_drawer.view',
            'category.manage','chair_rent.manage','chair_rent.view','client.balance','client.block',
            'client.create','client.delete','client.edit','client.erase','client.export','client.fields',
            'client.import','client.invite','client.notes','client.photos','client.tags','client.view',
            'client.wallet_refund','combo.manage','commission.cancel','commission.pay','commission.rules',
            'commission.view','deposit.forfeit','deposit.view','expense.create','expense.delete','expense.edit',
            'expense.view','finance.ledger','finance.settings','giftcard.redeem','giftcard.sell',
            'giftcard.view','invoice.create','invoice.view','invoice.void','look.create','look.delete',
            'look.edit','look.settings','loyalty.classic_card','loyalty.enroll','loyalty.manage',
            'loyalty.redeem','loyalty.stamp','loyalty.view','membership.freeze','membership.manage',
            'membership.members','message.read','message.report','message.send','messaging.log',
            'package.manage','package.sell','package.view','payment_link.create','payout.manage','payout.view',
            'payroll.advances','payroll.approve','payroll.mark_paid','payroll.run','payroll.view','pnl.view',
            'portfolio.manage','product.create','product.delete','product.edit','product.online','product.view',
            'promo.manage','promo.view','purchase_order.manage','purchase_order.receive','purchase_order.view',
            'quick_sale.manage','referral.manage','referral.view','report.bookings','report.clients',
            'report.custom','report.dashboard','report.revenue','report.revenue_plan','report.services',
            'report.team','resource.manage','review.reply','review.report','review.reports_view',
            'review_request.send','role.view','rota.manage','sale.create','sale.discount','sale.refund',
            'sale.view','sale.void','service.assign_staff','service.create','service.delete','service.edit',
            'service.price','service.products','shop_order.handle','shop_order.view','staff.create',
            'staff.deactivate','staff.edit','staff.invite','staff.schedule','staff.targets','stock.adjust',
            'stock.count','stock.locations','stock.transfer','stock.view','story.create','story.delete',
            'supplier.manage','supplier.view','tax.view','timeoff.approve','timeoff.manage','timeoff.request',
            'timeoff.view','timesheet.clock','timesheet.edit','timesheet.view','tip.manage','tip.view',
            'waitlist.manage','waitlist.offer','waitlist.view','wallet.view'],
        'MANAGER')
    ON CONFLICT DO NOTHING;


    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Receptionist', 'The front desk: everyone''s calendar, bookings, clients and the till.',
        ARRAY[
            'booking.cancel','booking.complete','booking.confirm','booking.conflict_override','booking.create',
            'booking.edit','booking.import','booking.manage_all','booking.move','booking.no_show',
            'booking.reminders','booking.slot_discounts','calendar.sync','calendar.view_all',
            'calendar.view_own','cash_drawer.close','cash_drawer.move','cash_drawer.open','cash_drawer.view',
            'client.balance','client.create','client.delete','client.edit','client.erase','client.fields',
            'client.import','client.notes','client.photos','client.tags','client.view','giftcard.redeem',
            'giftcard.sell','giftcard.view','loyalty.view','membership.members','message.read','message.report',
            'message.send','package.view','payment_link.create','product.view','promo.view','review.reply',
            'review.reports_view','role.view','sale.create','sale.discount','sale.view','shop_order.handle',
            'shop_order.view','stock.view','timeoff.request','timeoff.view','timesheet.clock','waitlist.manage',
            'waitlist.offer','waitlist.view'],
        'RECEPTIONIST')
    ON CONFLICT DO NOTHING;


    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Specialist', 'Their own calendar, their clients and the till.',
        ARRAY[
            'booking.cancel','booking.complete','booking.confirm','booking.create','booking.edit',
            'booking.move','booking.no_show','calendar.sync','calendar.view_own','cash_drawer.close',
            'cash_drawer.move','cash_drawer.open','cash_drawer.view','client.balance','client.create',
            'client.delete','client.edit','client.erase','client.fields','client.import','client.notes',
            'client.photos','client.tags','client.view','giftcard.redeem','giftcard.sell','giftcard.view',
            'loyalty.view','membership.members','message.read','message.report','message.send','package.view',
            'payment_link.create','product.view','promo.view','role.view','sale.create','sale.discount',
            'shop_order.handle','shop_order.view','stock.view','timeoff.request','timeoff.view',
            'timesheet.clock','waitlist.view'],
        'SPECIALIST')
    ON CONFLICT DO NOTHING;


    INSERT INTO business_roles (business_id, name, description, permissions, system_key)
    VALUES (b, 'Cashier', 'Takes payments and sees the day''s sales.',
        ARRAY[
            'calendar.sync','calendar.view_all','calendar.view_own','cash_drawer.close','cash_drawer.move',
            'cash_drawer.open','cash_drawer.view','client.view','giftcard.redeem','giftcard.sell',
            'giftcard.view','loyalty.view','membership.members','message.read','message.report','message.send',
            'package.view','payment_link.create','product.view','promo.view','role.view','sale.create',
            'sale.discount','sale.view','sale.void','shop_order.handle','shop_order.view','stock.view',
            'timeoff.request','timeoff.view','timesheet.clock','waitlist.view'],
        'CASHIER')
    ON CONFLICT DO NOTHING;


    -- A new team member gets Specialist unless the salon already chose another default.
    UPDATE business_roles SET is_default = TRUE
     WHERE business_id = b AND system_key = 'SPECIALIST'
       AND NOT EXISTS (SELECT 1 FROM business_roles WHERE business_id = b AND is_default);
END;
$$ LANGUAGE plpgsql;
