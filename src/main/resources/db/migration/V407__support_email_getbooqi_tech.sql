-- Support address moves to the getbooqi.tech domain (read by /api/public/platform -> supportEmail).
-- Only the e-mail key; support.whatsapp is untouched.
UPDATE platform_settings SET value = 'support@getbooqi.tech' WHERE key = 'support.email';
