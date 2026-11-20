-- In-hub notification center: when each team member last marked the bell as read.
CREATE TABLE IF NOT EXISTS hub_event_reads (
    business_id BIGINT    NOT NULL,
    user_id     BIGINT    NOT NULL,
    read_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    PRIMARY KEY (business_id, user_id)
);
