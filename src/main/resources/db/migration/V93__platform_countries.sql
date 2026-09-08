-- Which countries booqi operates in, and what money is used there.
--
-- Currency was a per-business free-text column (businesses.currency) with nothing
-- deciding what a valid value was, so a salon could be set to "zl", "PLN " or nothing at
-- all and every price in both apps rendered differently. A country is a platform-level
-- decision, not a salon's, and it carries the currency with it.
CREATE TABLE IF NOT EXISTS supported_countries (
    code          VARCHAR(2)   PRIMARY KEY,          -- ISO 3166-1 alpha-2
    name          VARCHAR(120) NOT NULL,
    currency      VARCHAR(3)   NOT NULL,             -- ISO 4217
    currency_symbol VARCHAR(8),
    dial_code     VARCHAR(8),
    default_locale VARCHAR(8),
    default_timezone VARCHAR(64),
    -- Off means: no new salon can be created there and it is hidden from the apps.
    -- Existing salons keep working — turning a country off must not cancel a booking.
    active        BOOLEAN      NOT NULL DEFAULT true,
    created_at    TIMESTAMP    NOT NULL DEFAULT now()
);

INSERT INTO supported_countries (code, name, currency, currency_symbol, dial_code, default_locale, default_timezone)
VALUES
    ('PL', 'Poland',         'PLN', 'zł', '+48',  'pl', 'Europe/Warsaw'),
    ('GB', 'United Kingdom', 'GBP', '£',  '+44',  'en', 'Europe/London'),
    ('DE', 'Germany',        'EUR', '€',  '+49',  'de', 'Europe/Berlin'),
    ('ES', 'Spain',          'EUR', '€',  '+34',  'es', 'Europe/Madrid'),
    ('AZ', 'Azerbaijan',     'AZN', '₼',  '+994', 'az', 'Asia/Baku')
ON CONFLICT (code) DO NOTHING;

-- Which country a salon is in. Null for everything created before this existed; the
-- admin app is where that gets filled in rather than a guess from the address.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS country_code VARCHAR(2)
    REFERENCES supported_countries (code);
CREATE INDEX IF NOT EXISTS idx_businesses_country ON businesses (country_code);

-- Suspending a salon: it disappears from the apps and takes no bookings, without
-- deleting anything. Deleting a salon with a year of appointments behind it is not an
-- administrative action, it is data loss.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS suspended_at     TIMESTAMP;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS suspended_reason VARCHAR(255);
