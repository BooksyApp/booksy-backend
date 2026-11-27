package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The double-booking guard under real concurrency: the GiST constraint only sees raw [start,end) overlap, so two
 * bookings that collide only through a cleanup buffer (10:00-11:00 +10 min, and 11:05-11:35) could both pass a
 * check-then-insert. With {@link CustomerBookingService#lockStaffDay} taken first, the check and the insert of
 * each writer are serialised per staff-day: exactly one wins. Different staff or days never wait on each other.
 */
@Testcontainers(disabledWithoutDocker = true)
class StaffDayLockConcurrencyTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final LocalDate DAY = LocalDate.of(2030, 1, 8);

    private JdbcTemplate jdbc() throws Exception {
        SimpleDriverDataSource ds = new SimpleDriverDataSource(new org.postgresql.Driver(), POSTGRES.getJdbcUrl(),
                POSTGRES.getUsername(), POSTGRES.getPassword());
        return new JdbcTemplate(ds);
    }

    /** One writer: lock, re-check the buffer-inclusive window, (slowly) insert. Returns true when it booked. */
    private static boolean tryBook(JdbcTemplate jdbc, TransactionTemplate tx, long staff, int start, int end, int buffer) {
        Boolean ok = tx.execute(st -> {
            CustomerBookingService.lockStaffDay(jdbc, staff, DAY);
            Integer clash = jdbc.queryForObject(
                    "SELECT count(*) FROM b WHERE staff = ? AND day = ? AND ? < occ_end AND occ_start < ?",
                    Integer.class, staff, DAY, start, end + buffer);
            if (clash != null && clash > 0) return false;
            try {
                Thread.sleep(50); // widen the race window
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            jdbc.update("INSERT INTO b (staff, day, occ_start, occ_end) VALUES (?, ?, ?, ?)", staff, DAY, start, end + buffer);
            return true;
        });
        return Boolean.TRUE.equals(ok);
    }

    @Test
    void onlyOneOfManyRacingBufferConflictingWritersWins() throws Exception {
        JdbcTemplate jdbc = jdbc();
        jdbc.execute("CREATE TABLE IF NOT EXISTS b (staff BIGINT, day DATE, occ_start INT, occ_end INT)");
        jdbc.execute("TRUNCATE b");
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));

        int writers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            final int k = i;
            results.add(pool.submit(() -> {
                go.await();
                // 10:00-11:00 (+10 cleanup) vs 11:01..11:04 starts: no raw overlap, only the buffer collides
                int start = k % 2 == 0 ? 600 : 661 + k / 2;
                return tryBook(jdbc, tx, 7, start, start + (k % 2 == 0 ? 60 : 30), 10);
            }));
        }
        go.countDown();
        int won = 0;
        for (Future<Boolean> f : results) if (f.get(30, TimeUnit.SECONDS)) won++;
        pool.shutdown();

        assertThat(won).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM b", Integer.class)).isEqualTo(1);
        // another staff member the same day is not blocked by staff 7's lock
        assertThat(tryBook(jdbc, tx, 8, 600, 660, 10)).isTrue();
    }
}
