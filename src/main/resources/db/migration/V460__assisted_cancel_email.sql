-- "Dəvəti ləğv et": when the admin tells the salon owner by e-mail that the invite is closed, remember it, so the same
-- cancellation is never mailed twice. A resend (Geri al) clears it, so a later cancel may tell the owner again.
ALTER TABLE assisted_salons ADD COLUMN IF NOT EXISTS cancel_email_sent_at TIMESTAMP;
