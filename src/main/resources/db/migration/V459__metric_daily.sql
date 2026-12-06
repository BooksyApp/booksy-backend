-- Daily snapshot of state metrics that keep no history anywhere else (live salons, bookable salons, salons by state,
-- active customers/salons, MRR, wallet liability, pipeline stages, open inbox by type, open tickets).
-- One row per (Baku day, metric key). Written nightly by MetricDailyJob; no backfill: the series starts the day the job first ran.
CREATE TABLE IF NOT EXISTS metric_daily (
    day         DATE         NOT NULL,
    metric      VARCHAR(80)  NOT NULL,
    value       NUMERIC(18, 2),
    recorded_at TIMESTAMP    NOT NULL DEFAULT NOW(),
    PRIMARY KEY (day, metric)
);
CREATE INDEX IF NOT EXISTS idx_metric_daily_metric_day ON metric_daily (metric, day);
