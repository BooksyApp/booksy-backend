-- FG-W2-05 (rest): salon-defined custom client fields (text / number / date / select), set on
-- the client card and usable as a client-list filter. One definition list per salon; values
-- live on (client, field). public_id from the start (V147 convention): only it leaves the server.
CREATE TABLE IF NOT EXISTS client_field_defs (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name        VARCHAR(60)  NOT NULL,
    field_type  VARCHAR(10)  NOT NULL,
    options     VARCHAR(1200),
    sort_order  INT          NOT NULL DEFAULT 0,
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT ux_client_field_defs_name UNIQUE (business_id, name),
    CONSTRAINT chk_client_field_type CHECK (field_type IN ('TEXT', 'NUMBER', 'DATE', 'SELECT'))
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_client_field_defs_public_id ON client_field_defs (public_id);

CREATE TABLE IF NOT EXISTS client_field_values (
    client_id BIGINT       NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    field_id  BIGINT       NOT NULL REFERENCES client_field_defs (id) ON DELETE CASCADE,
    value     VARCHAR(500) NOT NULL,
    PRIMARY KEY (client_id, field_id)
);
CREATE INDEX IF NOT EXISTS idx_client_field_values_field ON client_field_values (field_id);
