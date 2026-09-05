-- #281: multi-service "cart" booking had no way to link several Appointment rows into
-- one visit — every booking request created exactly one, unrelated row. A NULL
-- visit_id means "not part of a multi-service visit" (the vast majority of rows,
-- same convention as series_id from #278 for recurring bookings — a visit and a
-- series are different relationships, hence two separate columns rather than reusing
-- one: a series is the SAME service repeated over time, a visit is DIFFERENT services
-- booked back-to-back in one sitting).
ALTER TABLE appointments ADD COLUMN visit_id UUID;

CREATE INDEX idx_appointments_visit_id ON appointments (visit_id) WHERE visit_id IS NOT NULL;
