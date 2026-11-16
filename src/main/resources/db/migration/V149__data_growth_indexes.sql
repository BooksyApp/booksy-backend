-- booqi-data 2026-11-16: indexes for growth (business/data/data-growth-2026-11-16.md).
-- Measured on staging: appointments.service_id is a foreign key with no index (deleting or
-- reporting on a service scans every booking), and four indexes repeat the leading column
-- of another index on the same table, so every booking/sale/notification/refresh-token
-- insert maintained an index no query needs. All statements are idempotent; to undo, re-run
-- the CREATE INDEX lines from the comments below.

CREATE INDEX IF NOT EXISTS idx_appointments_service_id ON appointments (service_id);

-- covered by UNIQUE refresh_tokens_token_key (token)
--   undo: CREATE INDEX idx_refresh_tokens_token ON refresh_tokens (token);
DROP INDEX IF EXISTS idx_refresh_tokens_token;

-- covered by idx_appointments_business_date (business_id, appointment_date)
--   undo: CREATE INDEX idx_appointments_business_id ON appointments (business_id);
DROP INDEX IF EXISTS idx_appointments_business_id;

-- covered by idx_sales_business_date (business_id, sale_date)
--   undo: CREATE INDEX idx_sales_business_id ON sales (business_id);
DROP INDEX IF EXISTS idx_sales_business_id;

-- covered by idx_notification_log_booking_type (booking_id, type)
--   undo: CREATE INDEX idx_notification_log_booking_id ON notification_log (booking_id);
DROP INDEX IF EXISTS idx_notification_log_booking_id;
