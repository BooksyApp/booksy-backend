-- FG-W2-02: a staff member may charge their own price / take their own time for a service.
-- NULL = use the service's own price / duration.
ALTER TABLE service_staff_assignments ADD COLUMN price NUMERIC(10,2);
ALTER TABLE service_staff_assignments ADD COLUMN duration_minutes INTEGER;
