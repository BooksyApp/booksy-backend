-- Salon → salon referral (BUSINESS_REFERRAL). The referrer earns a free month of the Salon
-- plan once the referred salon is really using booqi; before paid plans start (T0) everyone
-- is free anyway, so a qualified usage is held as a credit (REWARDED, reward_applied_at NULL)
-- and applied to the referrer's subscription at T0.
ALTER TABLE referral_usages ADD COLUMN IF NOT EXISTS reward_applied_at TIMESTAMP;

-- A salon can be brought in by one salon only.
CREATE UNIQUE INDEX IF NOT EXISTS uq_referral_usage_referred_business
    ON referral_usages (referred_business_id) WHERE referred_business_id IS NOT NULL;

-- One live salon-invite code per salon (find-or-create relies on it).
CREATE UNIQUE INDEX IF NOT EXISTS uq_referral_code_salon_invite
    ON referral_codes (business_id) WHERE type = 'BUSINESS_REFERRAL' AND status = 'ACTIVE';
