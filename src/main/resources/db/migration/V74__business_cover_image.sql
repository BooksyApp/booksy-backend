-- customer-app #4: every salon in the app renders the same stock photo, because
-- businesses had nowhere to put one. There is no file storage in this system yet,
-- so this is a URL the salon supplies (their own site, their Instagram CDN, a
-- hosted image) rather than an upload — the smallest change that lets a salon look
-- like itself. Null means the client falls back to the stock image, as today.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS cover_image_url VARCHAR(1000);
