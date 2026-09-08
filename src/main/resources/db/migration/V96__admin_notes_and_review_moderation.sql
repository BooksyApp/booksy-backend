-- Two things the back office could not do, both of which ended as a decision nobody
-- could reconstruct later.
--
-- 1. Support had nowhere to write down what it had already done. Every call about the
--    same salon started from nothing: the audit trail records WHAT changed, never why,
--    and never the half of the story that did not change anything.
-- 2. The only thing that could be done about a bad review was to delete it. A review
--    naming a member of staff, or carrying a phone number, has to come off the salon's
--    page — but deleting it destroys the evidence for the complaint that follows.
--    Hiding keeps the row and takes it out of every public read.

CREATE TABLE IF NOT EXISTS admin_notes (
    id           BIGSERIAL    PRIMARY KEY,
    -- What the note is about: 'business', 'user', 'booking'. Deliberately loose, so a
    -- new thing to take notes on does not need a migration.
    target_type  VARCHAR(32)  NOT NULL,
    target_id    VARCHAR(64)  NOT NULL,
    author_email VARCHAR(255) NOT NULL,
    body         TEXT         NOT NULL,
    -- A note that has to be seen: a payment dispute, a safeguarding issue. Shows at the
    -- top of the record rather than in the history.
    pinned       BOOLEAN      NOT NULL DEFAULT false,
    created_at   TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_admin_notes_target ON admin_notes (target_type, target_id, created_at DESC);

ALTER TABLE reviews ADD COLUMN IF NOT EXISTS hidden        BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS hidden_reason VARCHAR(255);
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS hidden_at     TIMESTAMP;

-- Every public read filters on this, so it has to be cheap on the salon page.
CREATE INDEX IF NOT EXISTS idx_reviews_visible ON reviews (business_id) WHERE hidden = false;
