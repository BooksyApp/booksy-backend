-- #285: multi-location was a fragile same-owner-sibling workaround — a "branch" was
-- just an independent businesses row inferred to belong to a parent via
-- "category = 'BRANCH' AND owner_id = parent.owner_id", with no real relationship
-- column. That inference is imprecise by construction: an owner with more than one
-- non-branch business would have every branch appear to belong to ALL of them.
--
-- This adds the real column and switches branch creation/lookup to use it
-- (BusinessService). Full multi-location (shared client list, cross-location
-- reporting, staff at multiple locations) stays out of scope — this only fixes how
-- locations know about each other, not how they share operational data.
ALTER TABLE businesses ADD COLUMN parent_business_id BIGINT REFERENCES businesses(id);

CREATE INDEX idx_businesses_parent_business_id ON businesses (parent_business_id)
    WHERE parent_business_id IS NOT NULL;

-- One-time backfill for existing BRANCH-category rows, replicating today's runtime
-- inference as closely as data allows: pick the earliest-created non-BRANCH business
-- with the same owner as this branch's single parent. Where an owner genuinely has
-- more than one such business (the exact ambiguity this migration exists to remove),
-- this is a best-effort, deterministic choice for historical data — new branches
-- created after this migration always have an unambiguous, explicit parent.
UPDATE businesses b
SET parent_business_id = sub.parent_id
FROM (
    SELECT DISTINCT ON (branch.id) branch.id AS branch_id, parent.id AS parent_id
    FROM businesses branch
    JOIN businesses parent
      ON parent.owner_id = branch.owner_id
     AND parent.category IS DISTINCT FROM 'BRANCH'
     AND parent.id <> branch.id
    WHERE branch.category = 'BRANCH'
    ORDER BY branch.id, parent.id ASC
) sub
WHERE b.id = sub.branch_id AND b.parent_business_id IS NULL;
