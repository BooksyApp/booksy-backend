-- #306: no i18n support existed at all — email templates and API messages were
-- hardcoded English strings, with nowhere to record which locale a client/customer
-- wants. This adds the storage side; MessageSource + messages_*.properties (added
-- alongside this migration) is the rendering side.
ALTER TABLE appointments ADD COLUMN preferred_locale VARCHAR(10) NOT NULL DEFAULT 'en';
ALTER TABLE waitlist_entries ADD COLUMN preferred_locale VARCHAR(10) NOT NULL DEFAULT 'en';
