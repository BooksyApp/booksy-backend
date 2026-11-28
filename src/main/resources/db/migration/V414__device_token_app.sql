-- Which mobile app registered the token: CUSTOMER (az.booqi.app) or BUSINESS (az.booqi.business).
-- NULL = registered before this column existed, i.e. the business app (the customer app sent Expo tokens).
ALTER TABLE device_tokens ADD COLUMN IF NOT EXISTS app VARCHAR(16);
