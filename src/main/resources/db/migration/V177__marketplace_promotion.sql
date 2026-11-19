-- FG-W4-11: a salon opts in to marketplace promotion. A free flag: no payment, and it only breaks ties in the name search.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS is_promoted BOOLEAN NOT NULL DEFAULT FALSE;
