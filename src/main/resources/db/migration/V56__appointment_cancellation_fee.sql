-- #308: BusinessPolicyApi.cancellationFee() has computed the correct late-cancellation
-- fee (business's cancellation_window_hours + late_cancellation_fee, set since V41) since
-- it was written — nothing ever called it. CustomerBookingService.cancel() transitioned
-- an appointment straight to CANCELLED with no notion of a minimum-notice window at all.
-- This column lets the (now-wired-in) fee actually be recorded against the appointment
-- it was charged against, so a business can see/invoice it.
ALTER TABLE appointments ADD COLUMN cancellation_fee DECIMAL(10, 2);
