-- Founder rule: adding a team member always emails an invitation. Remember whether the
-- invitation email was actually queued, so the team list can show "failed — resend"
-- instead of a "sent" badge for a mail that never left.
ALTER TABLE staff_invites ADD COLUMN IF NOT EXISTS queued BOOLEAN NOT NULL DEFAULT TRUE;
