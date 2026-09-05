-- #284: staff and clients expect appointments to show up in their personal calendar —
-- standard in Fresha/Booksy (subscribe-to-calendar links, .ics export), completely
-- absent here. A calendar-subscription URL needs a long-lived secret in the URL
-- itself (calendar apps can't send an Authorization header when polling), so this is
-- deliberately its own opaque token, not the staff member's own login credentials.
CREATE TABLE calendar_feed_tokens (
    id          BIGSERIAL PRIMARY KEY,
    staff_id    BIGINT       NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    token       VARCHAR(64)  NOT NULL UNIQUE,
    created_at  TIMESTAMP    DEFAULT NOW(),
    UNIQUE (staff_id)
);
