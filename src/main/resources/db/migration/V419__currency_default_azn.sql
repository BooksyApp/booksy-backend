-- Azerbaijan-first launch (2026-12-01): a salon whose country is not resolved yet defaulted to PLN,
-- so new Baku salons could briefly show prices in złoty. New rows now default to AZN.
ALTER TABLE businesses ALTER COLUMN currency SET DEFAULT 'AZN';
-- Salons in Azerbaijan that still carry the old default.
UPDATE businesses SET currency = 'AZN'
 WHERE currency = 'PLN'
   AND (country ILIKE 'az%' OR country ILIKE 'azər%' OR country IS NULL OR country = '');
