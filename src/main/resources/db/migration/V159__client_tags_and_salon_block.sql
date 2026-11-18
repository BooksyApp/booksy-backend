-- FG-W2-05: the salon's own tags on a client (VIP, colour-regular, late payer...), coloured
-- by the salon and put on several clients at once. A campaign segment can then target a tag.
-- public_id from the start (V147 convention): only it ever leaves the server.
CREATE TABLE IF NOT EXISTS client_tags (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name        VARCHAR(40)  NOT NULL,
    colour      VARCHAR(7)   NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT ux_client_tags_name UNIQUE (business_id, name),
    CONSTRAINT chk_client_tag_colour CHECK (colour ~ '^#[0-9A-Fa-f]{6}$')
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_client_tags_public_id ON client_tags (public_id);

CREATE TABLE IF NOT EXISTS client_tag_links (
    client_id BIGINT NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    tag_id    BIGINT NOT NULL REFERENCES client_tags (id) ON DELETE CASCADE,
    PRIMARY KEY (client_id, tag_id)
);
CREATE INDEX IF NOT EXISTS idx_client_tag_links_tag ON client_tag_links (tag_id);

-- FG-W2-06: a salon blocks a client from booking online at that salon. The block lives on
-- the salon's own clients row (one per salon and email), so it never reaches another salon.
ALTER TABLE clients ADD COLUMN IF NOT EXISTS blocked_at TIMESTAMP;
ALTER TABLE clients ADD COLUMN IF NOT EXISTS block_reason VARCHAR(500);

-- FG-W2-05: a campaign segment may now be "TAG:<tag public id>" as well as the fixed names.
-- A UUID does not fit VARCHAR(30).
ALTER TABLE marketing_campaigns DROP CONSTRAINT IF EXISTS chk_campaign_segment;
ALTER TABLE marketing_campaigns ALTER COLUMN segment TYPE VARCHAR(60);
ALTER TABLE marketing_campaigns ADD CONSTRAINT chk_campaign_segment
    CHECK (segment IN ('LAPSED_60D', 'LAPSED_90D', 'TOP_SPENDERS') OR segment LIKE 'TAG:%');
