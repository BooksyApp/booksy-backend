-- A-06: the support address and WhatsApp number are ops' to change from the admin, not a
-- constant compiled into three apps. Read by /api/public/platform (supportEmail,
-- supportWhatsapp). WhatsApp stays empty until ops sets it; the hub hides its button then.
INSERT INTO platform_settings (key, value) VALUES
    ('support.email',    'support@booqi.app'),
    ('support.whatsapp', '')
ON CONFLICT (key) DO NOTHING;
