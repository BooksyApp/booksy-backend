-- Reward points for the platform referral programme, editable in the admin. Blank = the configured default (100 / 50).
INSERT INTO platform_settings (key, value) VALUES
    ('referral.referrer_points', ''),
    ('referral.new_user_points', '')
ON CONFLICT (key) DO NOTHING;
