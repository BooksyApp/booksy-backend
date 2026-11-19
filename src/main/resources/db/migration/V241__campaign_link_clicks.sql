-- FG-B-07: link clicks on campaign messages. Each recipient's message carries one signed link to
-- the salon's page; opening it is counted here (first/last time, total) and shown on the result page.
ALTER TABLE marketing_campaign_recipients ADD COLUMN IF NOT EXISTS click_count INT NOT NULL DEFAULT 0;
ALTER TABLE marketing_campaign_recipients ADD COLUMN IF NOT EXISTS first_clicked_at TIMESTAMP;
ALTER TABLE marketing_campaign_recipients ADD COLUMN IF NOT EXISTS last_clicked_at TIMESTAMP;
