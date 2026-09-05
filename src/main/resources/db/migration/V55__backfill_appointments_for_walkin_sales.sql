-- #458: AnalyticsService reads revenue/booking counts exclusively from
-- `appointments` (getPaymentMethods is the one exception — it reads `sales`
-- directly). A walk-in Quick Sale has always been able to leave
-- `sales.appointment_id` NULL, making that revenue invisible to Overview,
-- Revenue, Bookings, Clients, Services, Staff, Performance, Cancellations,
-- Peak Hours, Customer Retention and Profitability alike. SalesService now
-- links every NEW walk-in sale to a lightweight appointment row (see
-- SalesService#tryCreateLinkedAppointment) — this backfills the existing ones
-- so historical revenue stops being wrong too, not just future sales.
--
-- Each existing appointment-less sale gets a matching, already-COMPLETED/PAID
-- appointment row (30-minute default duration — the actual per-item duration
-- isn't reliably available for old rows) and its appointment_id is updated to
-- point at it. Wrapped per-row in its own sub-transaction: the
-- no_overlap_booking exclusion constraint could plausibly reject one row (the
-- same staff member already having a real appointment at that exact slot) —
-- skip that row rather than aborting the whole backfill.
DO $$
DECLARE
    sale_row RECORD;
    new_appt_id BIGINT;
    duration_minutes CONSTANT INT := 30;
    computed_end TIME;
BEGIN
    FOR sale_row IN
        SELECT s.id, s.business_id, s.staff_id, s.client_id, s.client_name, s.client_phone,
               s.client_email, s.sale_date, s.sale_time, s.total,
               (SELECT si.service_id FROM sale_items si WHERE si.sale_id = s.id ORDER BY si.id LIMIT 1) AS service_id,
               (SELECT si.service_name FROM sale_items si WHERE si.sale_id = s.id ORDER BY si.id LIMIT 1) AS service_name
        FROM sales s
        WHERE s.appointment_id IS NULL
    LOOP
        computed_end := sale_row.sale_time + (duration_minutes || ' minutes')::interval;
        IF computed_end <= sale_row.sale_time THEN
            computed_end := '23:59:59'::time;   -- wrapped past midnight — clamp, don't violate chk_time_order
        END IF;

        BEGIN
            INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date,
                start_time, end_time, status, payment_status, service_name, client_name, client_phone,
                client_email, price, notes, created_at, updated_at)
            VALUES (sale_row.business_id, sale_row.staff_id, sale_row.client_id, sale_row.service_id,
                sale_row.sale_date, sale_row.sale_time, computed_end, 'COMPLETED', 'PAID',
                COALESCE(sale_row.service_name, 'Walk-in sale'), sale_row.client_name, sale_row.client_phone,
                sale_row.client_email, sale_row.total, 'Backfilled for walk-in Quick Sale (#458)', NOW(), NOW())
            RETURNING id INTO new_appt_id;

            UPDATE sales SET appointment_id = new_appt_id, updated_at = NOW() WHERE id = sale_row.id;
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE 'V55 backfill: skipping sale % (%)', sale_row.id, SQLERRM;
        END;
    END LOOP;
END $$;
