-- salon-hub: "TO BE SETTLED" on the Sales page was always empty.
--
-- payment_status has never had a default and nothing set it on create — only the
-- deposit path (#302) ever wrote a value. So every ordinary booking sat at NULL, and
-- salon-hub filters that list with `paymentStatus === 'PENDING'`, which NULL never
-- matches. A salon had no screen listing today's visits still owing money, which is
-- the one thing that page exists to answer.
--
-- Reading it back as "PENDING" (as CustomerBookingService already does) papers over it
-- for one caller; the column is what every other reader sees, so fix the column.

ALTER TABLE appointments ALTER COLUMN payment_status SET DEFAULT 'PENDING';

-- Existing rows. A cancelled or no-show visit is not owed anything, so leave those
-- null rather than inventing a debt that would show up as unsettled forever.
UPDATE appointments
   SET payment_status = 'PENDING'
 WHERE payment_status IS NULL
   AND status NOT IN ('CANCELLED', 'NO_SHOW');
