-- FG-W3-11: one salon-written paragraph per booking email kind and language (az/en/ru).
-- Inserted into the hard-coded booking templates; no row (or a blank body) means nothing is inserted.
CREATE TABLE IF NOT EXISTS business_notification_texts (
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    kind        VARCHAR(20)  NOT NULL CHECK (kind IN ('CONFIRMATION', 'REMINDER', 'CANCELLATION')),
    locale      VARCHAR(2)   NOT NULL CHECK (locale IN ('az', 'en', 'ru')),
    body        VARCHAR(500) NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (business_id, kind, locale)
);
