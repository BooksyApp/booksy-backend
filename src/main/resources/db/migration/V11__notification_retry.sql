-- #212: FAILED notification sends were logged but never retried. Track delivery
-- attempts so a scheduled job can re-send transient failures with a cap.
ALTER TABLE notification_log ADD COLUMN IF NOT EXISTS attempts INT NOT NULL DEFAULT 0;
