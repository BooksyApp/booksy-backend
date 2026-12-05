-- Salon pipeline (2026-12-05): the back-office board for recruiting the first salons.
-- pipeline_leads: one row per salon we are talking to (Hedef -> Yazildi -> Cavab verdi -> Razilasdi -> Qurasdirilir -> Canli).
-- pipeline_events: the history of a lead (stage moves, messages sent, replies, notes). Internal only.
CREATE TABLE IF NOT EXISTS pipeline_leads (
    id              UUID         PRIMARY KEY,
    name            VARCHAR(200) NOT NULL,
    district        VARCHAR(200),
    channel         VARCHAR(16)  NOT NULL DEFAULT 'OTHER',
    instagram       VARCHAR(100),
    phone           VARCHAR(60),
    email           VARCHAR(255),
    stage           VARCHAR(16)  NOT NULL DEFAULT 'TARGET',
    owner           VARCHAR(120),
    next_step       VARCHAR(300),
    next_step_at    TIMESTAMPTZ,
    note            TEXT,
    source          VARCHAR(500),
    tier            VARCHAR(16),
    followers_approx INTEGER,
    rank            INTEGER,
    business_id     BIGINT,
    last_contact_at TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT chk_pipeline_channel CHECK (channel IN ('INSTAGRAM','WHATSAPP','IN_PERSON','EMAIL','OTHER')),
    CONSTRAINT chk_pipeline_stage CHECK (stage IN ('TARGET','WRITTEN','REPLIED','AGREED','SETTING_UP','LIVE','LOST'))
);
-- No duplicate imports: by Instagram handle when there is one, else by name + district.
CREATE UNIQUE INDEX IF NOT EXISTS ux_pipeline_leads_instagram ON pipeline_leads (lower(instagram)) WHERE instagram IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_pipeline_leads_name ON pipeline_leads (lower(name), lower(coalesce(district, ''))) WHERE instagram IS NULL;
CREATE INDEX IF NOT EXISTS idx_pipeline_leads_stage ON pipeline_leads (stage, updated_at DESC);
CREATE INDEX IF NOT EXISTS idx_pipeline_leads_due ON pipeline_leads (next_step_at) WHERE next_step_at IS NOT NULL;

CREATE TABLE IF NOT EXISTS pipeline_events (
    id       BIGSERIAL    PRIMARY KEY,
    lead_id  UUID         NOT NULL REFERENCES pipeline_leads (id) ON DELETE CASCADE,
    at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    kind     VARCHAR(16)  NOT NULL,
    text     VARCHAR(2000),
    by_actor VARCHAR(255),
    CONSTRAINT chk_pipeline_event_kind CHECK (kind IN ('STAGE','MESSAGE_SENT','REPLY','NOTE','FOLLOW_UP','IMPORT'))
);
CREATE INDEX IF NOT EXISTS idx_pipeline_events_lead ON pipeline_events (lead_id, at DESC);
CREATE INDEX IF NOT EXISTS idx_pipeline_events_stage ON pipeline_events (at) WHERE kind = 'STAGE';
