-- salon-hub Setup: "Notifications" and "Branding" were cards of labels with nothing
-- behind them — no table, no endpoint, no effect. This is the storage they needed.
--
-- Notifications are per business because they are the salon's decision: one salon wants a
-- reminder the evening before, another finds it a nuisance. Defaults match what the app
-- already does today, so an existing salon sees no change until it chooses one.
CREATE TABLE IF NOT EXISTS business_notification_settings (
    business_id           BIGINT PRIMARY KEY REFERENCES businesses (id) ON DELETE CASCADE,
    email_confirmation    BOOLEAN NOT NULL DEFAULT TRUE,
    email_reminder        BOOLEAN NOT NULL DEFAULT TRUE,
    email_cancellation    BOOLEAN NOT NULL DEFAULT TRUE,
    email_reschedule      BOOLEAN NOT NULL DEFAULT TRUE,
    email_waitlist        BOOLEAN NOT NULL DEFAULT TRUE,
    email_review_request  BOOLEAN NOT NULL DEFAULT TRUE,
    -- How long before the appointment the reminder goes out.
    reminder_hours_before INTEGER NOT NULL DEFAULT 24,
    -- Stored now and honoured by the sender, so the day a provider is connected the
    -- salon's existing choice already applies rather than everyone being opted in.
    sms_enabled           BOOLEAN NOT NULL DEFAULT FALSE,
    push_enabled          BOOLEAN NOT NULL DEFAULT FALSE,
    -- Who the email appears to come from. Null falls back to the business name.
    sender_name           VARCHAR(120),
    reply_to              VARCHAR(255),
    updated_at            TIMESTAMP NOT NULL DEFAULT now(),
    CONSTRAINT chk_reminder_hours CHECK (reminder_hours_before BETWEEN 1 AND 168)
);

-- Branding. There is no file storage in this system, so the logo is a URL the salon
-- supplies — the same decision as the cover photo in V74, and the same reason.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS logo_url       VARCHAR(1000);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS brand_color    VARCHAR(9);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS receipt_footer TEXT;
