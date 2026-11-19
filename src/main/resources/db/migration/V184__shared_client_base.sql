-- FG-W5-08: one owner may share clients across their own salons. Off by default; the owner
-- switches it on. A client copied into another of the owner's salons keeps a link to the
-- source row so the same client is not added twice.
CREATE TABLE IF NOT EXISTS owner_client_sharing (
    owner_id      BIGINT    PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    share_clients BOOLEAN   NOT NULL DEFAULT FALSE,
    updated_at    TIMESTAMP NOT NULL DEFAULT NOW()
);

ALTER TABLE clients ADD COLUMN IF NOT EXISTS shared_from_client_id BIGINT REFERENCES clients (id) ON DELETE SET NULL;
CREATE INDEX IF NOT EXISTS idx_clients_shared_from ON clients (shared_from_client_id) WHERE shared_from_client_id IS NOT NULL;
