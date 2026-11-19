-- FG-ADM-01: AZ launch prices (SOLO 0, SALON 29, STUDIO 59 AZN) and marketplace commission 0%.
-- Only fills the config while it has no plans, so anything an admin already saved is kept.
-- Plans are coming_soon: visible on the site, not sold. Admin changes prices and dates in ops > Pricing.
UPDATE pricing_config
SET config = '{"isFreeDuringLaunch":true,"launchBanner":{"az":"Launch dövründə pulsuz","en":"Free during launch","ru":"Бесплатно в период запуска","pl":"Za darmo w okresie startu"},"commission":{"AZ":{"marketplaceNewClientPct":0}},"plans":[{"id":"solo","visibility":"coming_soon","period":"month","name":{"az":"Solo","en":"Solo","ru":"Solo","pl":"Solo"},"prices":{"AZ":{"amount":0,"currency":"AZN"}}},{"id":"salon","visibility":"coming_soon","period":"month","name":{"az":"Salon","en":"Salon","ru":"Salon","pl":"Salon"},"prices":{"AZ":{"amount":29,"currency":"AZN"}}},{"id":"studio","visibility":"coming_soon","period":"month","name":{"az":"Studio","en":"Studio","ru":"Studio","pl":"Studio"},"prices":{"AZ":{"amount":59,"currency":"AZN"}}}]}',
    updated_at = now(),
    updated_by = 'migration V168'
WHERE id = 1 AND config LIKE '%"plans":[]%';
