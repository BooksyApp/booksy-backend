-- #119, #123: add indexes for query paths that currently do a full table scan.

-- #119: CustomerBookingController lists a customer's bookings via
-- findByClientEmailOrderByAppointmentDateDescStartTimeDesc — no index on client_email.
CREATE INDEX IF NOT EXISTS idx_appointments_client_email
    ON appointments (client_email);

-- #123: notification_log is scanned three ways with no covering index:
--   - deleteOlderThan(cutoff)  → the #202 PII retention purge, WHERE created_at < ?
--   - findByStatus(status)     → the #212 failed-send lookup
--   - countRecentSent(...)     → the #211 dedup check, WHERE booking_id = ? AND type = ? AND status IN (...)
CREATE INDEX IF NOT EXISTS idx_notification_log_created_at
    ON notification_log (created_at);

CREATE INDEX IF NOT EXISTS idx_notification_log_status
    ON notification_log (status);

CREATE INDEX IF NOT EXISTS idx_notification_log_booking_type
    ON notification_log (booking_id, type);
