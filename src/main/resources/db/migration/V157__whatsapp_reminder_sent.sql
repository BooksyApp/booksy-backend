-- FG-W1-01: the hub's manual WhatsApp reminder list marks a booking "sent" when the salon has
-- messaged the client; reopening the list shows it. Nullable, no default: small, instant.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS whatsapp_reminder_sent_at TIMESTAMPTZ;
