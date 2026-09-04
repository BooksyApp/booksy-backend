-- #299: reviews can be attributed to a staff member and tied to the visit they are
-- about, and a visit can only be reviewed once. rating is constrained to 1..5.
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS staff_id       BIGINT;
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS appointment_id BIGINT;
ALTER TABLE reviews ADD COLUMN IF NOT EXISTS updated_at     TIMESTAMP;

ALTER TABLE reviews ADD CONSTRAINT chk_reviews_rating
    CHECK (rating BETWEEN 1 AND 5) NOT VALID;
ALTER TABLE reviews ADD CONSTRAINT fk_reviews_staff
    FOREIGN KEY (staff_id) REFERENCES staff (id) ON DELETE SET NULL NOT VALID;
ALTER TABLE reviews ADD CONSTRAINT fk_reviews_appointment
    FOREIGN KEY (appointment_id) REFERENCES appointments (id) ON DELETE SET NULL NOT VALID;

CREATE UNIQUE INDEX IF NOT EXISTS uq_reviews_appointment
    ON reviews (appointment_id) WHERE appointment_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_reviews_staff_id ON reviews (staff_id);
