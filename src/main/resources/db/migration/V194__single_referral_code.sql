-- One referral code per person. A salon owner used to hold two: the salon invite code
-- (referral_codes, BUSINESS_REFERRAL) and the person's own booqi code (users.referral_code).
-- Now users.referral_code is THE code and the share link /r/<code> serves both sign-ups;
-- what the invited person signed up as is recorded on the referral (CUSTOMER or SALON).
--
-- Nothing is deleted: a retired code stays in referral_aliases and keeps resolving, and the
-- salon invite codes in referral_codes are untouched (they still resolve and still carry
-- the FREE_MONTH usage).

ALTER TABLE platform_referrals ADD COLUMN IF NOT EXISTS type VARCHAR(10) NOT NULL DEFAULT 'CUSTOMER';
ALTER TABLE platform_referrals ADD COLUMN IF NOT EXISTS referred_business_id BIGINT;
ALTER TABLE platform_referrals ADD CONSTRAINT chk_platform_referral_type CHECK (type IN ('CUSTOMER', 'SALON'));
CREATE INDEX IF NOT EXISTS idx_platform_referrals_business ON platform_referrals (referred_business_id)
    WHERE referred_business_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS referral_aliases (
    id          BIGSERIAL PRIMARY KEY,
    alias_code  VARCHAR(40) NOT NULL,
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at  TIMESTAMP   NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_referral_aliases_code ON referral_aliases (UPPER(alias_code));
CREATE INDEX IF NOT EXISTS idx_referral_aliases_user ON referral_aliases (user_id);

-- Owners with both codes: the salon code becomes primary, the person's own code an alias.
-- (An owner with several salons gets the oldest one's code; the others keep resolving
-- through referral_codes.) Skipped if the salon code is already some other user's code.
CREATE TEMP TABLE _ref_primary ON COMMIT DROP AS
SELECT DISTINCT ON (b.owner_id) b.owner_id AS user_id, rc.code AS salon_code, u.referral_code AS old_code
  FROM referral_codes rc
  JOIN businesses b ON b.id = rc.business_id
  JOIN users u ON u.id = b.owner_id
 WHERE rc.type = 'BUSINESS_REFERRAL' AND rc.status = 'ACTIVE'
   AND b.owner_id IS NOT NULL
   AND u.referral_code IS NOT NULL
   AND UPPER(u.referral_code) <> UPPER(rc.code)
   AND LENGTH(rc.code) <= 16
   AND NOT EXISTS (SELECT 1 FROM users x WHERE UPPER(x.referral_code) = UPPER(rc.code))
 ORDER BY b.owner_id, rc.id;

INSERT INTO referral_aliases (alias_code, user_id)
SELECT old_code, user_id FROM _ref_primary
ON CONFLICT DO NOTHING;

UPDATE users u SET referral_code = p.salon_code
  FROM _ref_primary p
 WHERE u.id = p.user_id
   AND EXISTS (SELECT 1 FROM referral_aliases a WHERE a.user_id = p.user_id AND UPPER(a.alias_code) = UPPER(p.old_code));

-- Salon invites already made become SALON referrals, so the stats are complete from day one.
INSERT INTO platform_referrals (referrer_user_id, referred_user_id, code, status, type, referred_business_id, created_at)
SELECT rb.owner_id, nb.owner_id, rc.code,
       CASE WHEN u.status = 'REWARDED' THEN 'QUALIFIED' ELSE 'PENDING' END,
       'SALON', u.referred_business_id, u.used_at
  FROM referral_usages u
  JOIN referral_codes rc ON rc.id = u.referral_code_id AND rc.type = 'BUSINESS_REFERRAL'
  JOIN businesses rb ON rb.id = rc.business_id
  JOIN businesses nb ON nb.id = u.referred_business_id
 WHERE rb.owner_id IS NOT NULL AND nb.owner_id IS NOT NULL AND rb.owner_id <> nb.owner_id
   AND u.status IN ('PENDING', 'REWARDED')
ON CONFLICT (referred_user_id) DO NOTHING;
