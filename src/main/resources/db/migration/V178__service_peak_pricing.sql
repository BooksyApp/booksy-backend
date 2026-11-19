-- FG-W4-06: a salon's peak-hour surcharge per service, for online customer bookings only.
-- A rule is a weekday (ISO 1 = Monday ... 7 = Sunday), a clock window and a percent (1-30).
-- Off by default: a service with no rows is priced as before. See booking/service/PeakPricing.
CREATE TABLE IF NOT EXISTS service_peak_rules (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT        NOT NULL,
    service_id  BIGINT        NOT NULL REFERENCES services (id) ON DELETE CASCADE,
    weekday     SMALLINT      NOT NULL,
    start_time  TIME          NOT NULL,
    end_time    TIME          NOT NULL,
    percent     NUMERIC(4, 1) NOT NULL,
    created_at  TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_peak_rule_weekday CHECK (weekday BETWEEN 1 AND 7),
    CONSTRAINT chk_peak_rule_window  CHECK (start_time < end_time),
    CONSTRAINT chk_peak_rule_percent CHECK (percent > 0 AND percent <= 30)
);

CREATE INDEX IF NOT EXISTS idx_service_peak_rules_service ON service_peak_rules (service_id);
