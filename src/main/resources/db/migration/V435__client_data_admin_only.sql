-- Also business.audit_log (activity log): admin-only too, the salon has no use for it.
-- Founder rule 2026-12-04: nobody inside a salon (owner, manager, receptionist, specialist, any
-- custom role) may edit, delete, erase, import, export or change the custom fields of client
-- data; only a platform ADMIN can. The server refuses these routes for every salon user
-- (TeamPermissions.adminOnlyDenial) and no role can hold the keys (TeamPermission.adminOnly);
-- this strips them from the stored roles and from the preset roles new salons are seeded with.
UPDATE business_roles
   SET permissions = array_remove(array_remove(array_remove(array_remove(array_remove(array_remove(array_remove(
           permissions, 'client.edit'), 'client.delete'), 'client.erase'), 'client.import'),
           'client.export'), 'client.fields'), 'business.audit_log'),
       updated_at = NOW()
 WHERE permissions && ARRAY['client.edit','client.delete','client.erase','client.import','client.export','client.fields','business.audit_log'];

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
            'booking.move','booking.no_show','booking.reminders','booking.slot_discounts',
            'business.closures','business.consent_forms','business.google_review','business.hours',
            'business.notifications','business.online_booking','business.online_sales','business.photos',
            'business.profile','business.staff_assignment','calendar.sync','calendar.sync_all',
            'calendar.view_all','calendar.view_own','campaign.create','campaign.send','campaign.view',
            'cash_drawer.close','cash_drawer.history','cash_drawer.move','cash_drawer.open','cash_drawer.view',
            'category.manage','chair_rent.manage','chair_rent.view','client.balance','client.block',
            'client.create',
            'client.invite','client.notes','client.photos','client.tags','client.view',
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
            'client.balance','client.create',
            'client.notes','client.photos','client.tags','client.view','giftcard.redeem',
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
            'client.notes',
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
