-- Business app salon profile: building / apartment / postcode / country name were sent
-- and silently dropped. All optional free text; country is the display name, not the
-- ISO code (that stays in country_code).
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS building_number  VARCHAR(20);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS apartment_number VARCHAR(20);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS zip_code         VARCHAR(20);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS country          VARCHAR(80);
