-- SRE 2026-11-15: composite indexes for the hottest date-range reads.
--
-- appointments: the slot calculation reads one salon's bookings for one day
-- (findByBusinessIdAndAppointmentDate) once per master x service x day it probes, and the
-- hub calendar / client list read a salon's bookings by date range. Only single-column
-- indexes existed (business_id, appointment_date), so a busy salon's whole booking history
-- was read and filtered on every call.
CREATE INDEX IF NOT EXISTS idx_appointments_business_date
    ON appointments (business_id, appointment_date);

-- sales: the till, Money and analytics read a salon's sales by sale_date range.
CREATE INDEX IF NOT EXISTS idx_sales_business_date
    ON sales (business_id, sale_date);

-- appointments by client record (client card, booked-client checks); most rows have one.
CREATE INDEX IF NOT EXISTS idx_appointments_client_id
    ON appointments (client_id) WHERE client_id IS NOT NULL;
