-- Operator-edited wording for booking emails (confirmation, reminder, cancellation), per language.
-- A missing row means "use the text bundled with the code" (messages*.properties).
CREATE TABLE IF NOT EXISTS message_overrides (
    id          BIGSERIAL    PRIMARY KEY,
    msg_key     VARCHAR(120) NOT NULL,
    locale      VARCHAR(5)   NOT NULL,
    text        TEXT         NOT NULL,
    updated_by  VARCHAR(255),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_message_overrides UNIQUE (msg_key, locale)
);
