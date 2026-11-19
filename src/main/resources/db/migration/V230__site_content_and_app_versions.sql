-- Website content the operator edits from booqi-admin: home banners, FAQ, legal pages, SEO texts.
-- Plain text only (blank line = paragraph): the site renders it as text, never as markup.
CREATE TABLE IF NOT EXISTS site_content (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    kind        VARCHAR(12)  NOT NULL CHECK (kind IN ('banner', 'faq', 'page', 'seo')),
    slug        VARCHAR(80),
    locale      VARCHAR(5)   NOT NULL DEFAULT 'az',
    title       VARCHAR(200) NOT NULL,
    body        TEXT         NOT NULL DEFAULT '',
    group_name  VARCHAR(80),
    link_url    VARCHAR(500),
    image_url   VARCHAR(500),
    sort_order  INTEGER      NOT NULL DEFAULT 0,
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    starts_at   TIMESTAMPTZ,
    ends_at     TIMESTAMPTZ,
    updated_by  VARCHAR(255),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_site_content_kind ON site_content (kind, locale, sort_order);

-- Customer app versions: a soft "update available" next to the existing hard minimum.
INSERT INTO platform_settings (key, value) VALUES
    ('app.latest_version', ''),
    ('app.ios_url', ''),
    ('app.android_url', '')
ON CONFLICT (key) DO NOTHING;
