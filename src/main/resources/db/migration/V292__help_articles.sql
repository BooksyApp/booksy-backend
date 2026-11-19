-- Help center: articles written in the back office, read by customers (booqi-web /help) and by salons
-- (salon-hub /help, "?" links, Cmd+K). Markdown body (rendered without raw HTML by the apps); one row
-- per language, the same slug in every language, falling back to Azerbaijani when a translation is missing.
CREATE TABLE IF NOT EXISTS help_articles (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    audience    VARCHAR(10)  NOT NULL CHECK (audience IN ('customer', 'salon')),
    category    VARCHAR(40)  NOT NULL,
    slug        VARCHAR(80)  NOT NULL CHECK (slug ~ '^[a-z0-9][a-z0-9-]*$'),
    locale      VARCHAR(2)   NOT NULL CHECK (locale IN ('az', 'en', 'ru')),
    title       VARCHAR(200) NOT NULL,
    body        TEXT         NOT NULL DEFAULT '',
    sort_order  INTEGER      NOT NULL DEFAULT 0,
    published   BOOLEAN      NOT NULL DEFAULT FALSE,
    updated_by  VARCHAR(255),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    UNIQUE (slug, locale)
);
CREATE INDEX IF NOT EXISTS idx_help_articles_list ON help_articles (audience, locale, category, sort_order);
