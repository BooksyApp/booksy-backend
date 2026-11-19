-- Web push: a browser subscription (endpoint + keys, as JSON) is stored in device_tokens with
-- platform WEB, and is longer than the 500 characters an Expo/FCM token needs.
ALTER TABLE device_tokens ALTER COLUMN token TYPE TEXT;
