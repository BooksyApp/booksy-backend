-- A campaign a salon can actually run: pause it, restart it, change what it spends.
--
-- V109/V110 sold a run and then left it alone until it expired. That is a purchase, not a
-- campaign — and it is the one thing every ad platform lets an advertiser do, because the
-- reasons to stop are ordinary: the salon is fully booked this week, a stylist is off, the
-- rate is not returning enough. A salon that cannot stop spending stops spending with us.
ALTER TABLE salon_promotions DROP CONSTRAINT IF EXISTS chk_salon_promotions_status;
ALTER TABLE salon_promotions ADD CONSTRAINT chk_salon_promotions_status
    CHECK (status IN ('PENDING', 'ACTIVE', 'PAUSED', 'ENDED', 'CANCELLED'));

-- Paused days are not spent days.
--
-- The salon paid for a number of days of delivery, so pausing has to give that day back
-- rather than burn it while nothing is being shown. Counted here and added to the end when
-- the campaign resumes, which is also the honest answer to "what am I getting for what I
-- already paid".
ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS paused_at TIMESTAMP;
