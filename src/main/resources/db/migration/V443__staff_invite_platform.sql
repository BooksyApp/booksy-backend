-- Phone platform chosen when a team member is added (IOS | ANDROID). Null = legacy.
ALTER TABLE staff_invites ADD COLUMN IF NOT EXISTS platform varchar(7);
ALTER TABLE staff ADD COLUMN IF NOT EXISTS platform varchar(7);
