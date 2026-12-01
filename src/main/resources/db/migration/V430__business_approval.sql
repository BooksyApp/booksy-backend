-- Founder rule 2026-12-02: a new salon is reviewed by booqi before it can use the product.
-- The column defaults to APPROVED so every salon that exists today (the real ones included)
-- is grandfathered, and only the sign-up paths write PENDING explicitly.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS approval_status VARCHAR(16) NOT NULL DEFAULT 'APPROVED';
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS approval_note TEXT;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS approved_at TIMESTAMP;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS approved_by VARCHAR(255);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS rejected_reason TEXT;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS rejected_at TIMESTAMP;
-- The owner's decision mail is queued after the decision commits; NULL with a decision = retry.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS approval_mail_queued_at TIMESTAMP;

UPDATE businesses SET approval_status = 'APPROVED',
                      approved_at = COALESCE(approved_at, now()),
                      approved_by = COALESCE(approved_by, 'grandfathered (V430)'),
                      approval_mail_queued_at = COALESCE(approval_mail_queued_at, now());

ALTER TABLE businesses DROP CONSTRAINT IF EXISTS chk_business_approval_status;
ALTER TABLE businesses ADD CONSTRAINT chk_business_approval_status
    CHECK (approval_status IN ('PENDING', 'APPROVED', 'REJECTED'));

CREATE INDEX IF NOT EXISTS idx_businesses_approval_open
    ON businesses (approval_status, created_at) WHERE approval_status <> 'APPROVED';

-- Admin switch: false = new salons are approved on sign-up (the old behaviour).
INSERT INTO platform_settings (key, value) VALUES ('business.approval_required', 'true')
    ON CONFLICT (key) DO NOTHING;
