-- FG-W5-02 (rest): a chair renter's bookings and sales are the renter's money, not the salon's.
-- ONE predicate, is_chair_renter(staff, day), decides it; the views below are the only place it
-- is applied. Salon reports (analytics, dashboard, P&L, ledger, tax summary, revenue plan) read
-- salon_appointments / salon_sales; "İcarəçi gəliri" reads renter_appointments / renter_sales.
-- NOTE: a view freezes the column list of the table at creation. A report query that needs a
-- column added to appointments or sales later must recreate the views (see this file).

ALTER TABLE chair_rentals ADD COLUMN IF NOT EXISTS ended_on DATE;
-- A rental stopped before this migration has no end date: its past stays the salon's (no
-- history is moved by a guess). A rental stopped from now on records the day it ended.

CREATE OR REPLACE FUNCTION is_chair_renter(p_staff BIGINT, p_day DATE) RETURNS BOOLEAN
    LANGUAGE sql STABLE AS $$
    SELECT EXISTS (
        SELECT 1 FROM chair_rentals cr
        WHERE cr.staff_id = p_staff
          AND p_day >= cr.starts_on
          AND ((cr.active AND cr.ended_on IS NULL) OR p_day <= cr.ended_on))
$$;

-- A sale belongs to the staff member who did the booking, else to the seller on the sale.
CREATE OR REPLACE VIEW salon_appointments AS
    SELECT a.* FROM appointments a WHERE NOT is_chair_renter(a.staff_id, a.appointment_date);
CREATE OR REPLACE VIEW renter_appointments AS
    SELECT a.* FROM appointments a WHERE is_chair_renter(a.staff_id, a.appointment_date);

CREATE OR REPLACE VIEW salon_sales AS
    SELECT s.* FROM sales s
    WHERE NOT is_chair_renter(COALESCE((SELECT ap.staff_id FROM appointments ap WHERE ap.id = s.appointment_id), s.staff_id), s.sale_date);
CREATE OR REPLACE VIEW renter_sales AS
    SELECT s.* FROM sales s
    WHERE is_chair_renter(COALESCE((SELECT ap.staff_id FROM appointments ap WHERE ap.id = s.appointment_id), s.staff_id), s.sale_date);
