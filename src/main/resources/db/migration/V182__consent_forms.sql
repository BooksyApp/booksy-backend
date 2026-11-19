-- FG-W4-02: digital forms and consent. A salon builds a form (text, long text, yes/no, single
-- choice, date, consent tick, signature = typed full name + consent tick) and attaches it to
-- services. After a booking for such a service a signed link is issued (token, no login),
-- valid until the end of the visit. The answers are stored with the signed name and time.
--
-- Additive only. Public ids follow V147: the BIGINT keys stay internal.

CREATE TABLE IF NOT EXISTS consent_forms (
    id          BIGSERIAL    PRIMARY KEY,
    public_id   UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name        VARCHAR(200) NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_consent_forms_public_id ON consent_forms (public_id);
CREATE INDEX IF NOT EXISTS idx_consent_forms_business ON consent_forms (business_id);

CREATE TABLE IF NOT EXISTS consent_form_fields (
    id          BIGSERIAL   PRIMARY KEY,
    form_id     BIGINT      NOT NULL REFERENCES consent_forms (id) ON DELETE CASCADE,
    field_key   VARCHAR(64) NOT NULL,
    position    INT         NOT NULL,
    field_type  VARCHAR(20) NOT NULL CHECK (field_type IN ('TEXT', 'LONG_TEXT', 'YES_NO', 'CHOICE', 'DATE', 'CONSENT', 'SIGNATURE')),
    label_az    TEXT        NOT NULL DEFAULT '',
    label_en    TEXT        NOT NULL DEFAULT '',
    label_ru    TEXT        NOT NULL DEFAULT '',
    options     TEXT,
    required    BOOLEAN     NOT NULL DEFAULT FALSE,
    sensitive   BOOLEAN     NOT NULL DEFAULT FALSE,
    UNIQUE (form_id, field_key)
);
CREATE INDEX IF NOT EXISTS idx_consent_form_fields_form ON consent_form_fields (form_id);

-- One form per service. Removing the form (or the service) removes the link.
CREATE TABLE IF NOT EXISTS consent_form_services (
    service_id BIGINT PRIMARY KEY REFERENCES services (id) ON DELETE CASCADE,
    form_id    BIGINT NOT NULL REFERENCES consent_forms (id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_consent_form_services_form ON consent_form_services (form_id);

CREATE TABLE IF NOT EXISTS consent_submissions (
    id             BIGSERIAL    PRIMARY KEY,
    public_id      UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id    BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    form_id        BIGINT       NOT NULL REFERENCES consent_forms (id) ON DELETE CASCADE,
    appointment_id BIGINT       NOT NULL REFERENCES appointments (id) ON DELETE CASCADE,
    client_id      BIGINT       REFERENCES clients (id) ON DELETE SET NULL,
    staff_id       BIGINT       REFERENCES staff (id) ON DELETE SET NULL,
    token          VARCHAR(64)  NOT NULL UNIQUE,
    expires_at     TIMESTAMP    NOT NULL,
    status         VARCHAR(16)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'SIGNED')),
    signed_name    VARCHAR(200),
    signed_at      TIMESTAMP,
    created_at     TIMESTAMP    NOT NULL DEFAULT NOW(),
    UNIQUE (appointment_id, form_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_consent_submissions_public_id ON consent_submissions (public_id);
CREATE INDEX IF NOT EXISTS idx_consent_submissions_client ON consent_submissions (client_id);
CREATE INDEX IF NOT EXISTS idx_consent_submissions_business ON consent_submissions (business_id);

-- Answers keep the label and sensitivity as they were when signed, so a later edit of the form
-- does not change what the client agreed to.
CREATE TABLE IF NOT EXISTS consent_answers (
    id            BIGSERIAL   PRIMARY KEY,
    submission_id BIGINT      NOT NULL REFERENCES consent_submissions (id) ON DELETE CASCADE,
    field_key     VARCHAR(64) NOT NULL,
    field_type    VARCHAR(20) NOT NULL,
    label         TEXT        NOT NULL DEFAULT '',
    sensitive     BOOLEAN     NOT NULL DEFAULT FALSE,
    value         TEXT,
    position      INT         NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_consent_answers_submission ON consent_answers (submission_id);
