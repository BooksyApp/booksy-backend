package com.booksy.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.AvailabilityCache;
import com.booksy.booking.service.BookingAppointmentService;
import com.booksy.booking.service.BusinessClientDirectory;
import com.booksy.booking.service.ConsentFormService;
import com.booksy.platform.web.PageBounds;

/**
 * V134 availability versions + {@link AvailabilityCache}: every kind of change to bookable
 * time bumps the salon's version (so cached free times are evicted), unrelated writes do
 * not, the cache hits and misses as it should, and a stale cache can never double-book —
 * two concurrent bookings of the same slot end as one success and one 409.
 * Also: the client list (server-side insights, clients booked by id without a name).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AvailabilityCacheIntegrationTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    static final long BIZ = 41;
    static final long STAFF = 4101;
    static final long SERVICE = 4110;
    static final LocalDate DAY = LocalDate.now().plusDays(3);

    @Autowired JdbcTemplate jdbc;
    @Autowired AvailabilityCache cache;
    @Autowired BusinessClientDirectory clients;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Cache Biz', 'ACTIVE') ON CONFLICT (id) DO NOTHING", BIZ);
        jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (?, ?, 'Aysel') ON CONFLICT (id) DO NOTHING", STAFF, BIZ);
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (?, ?, 'Haircut', 30) ON CONFLICT (id) DO NOTHING",
                SERVICE, BIZ);
    }

    private long v() {
        return cache.version(BIZ);
    }

    /** Runs the write and asserts it moved the version (or not). */
    private void bumps(boolean expected, String sql, Object... args) {
        long before = v();
        jdbc.update(sql, args);
        if (expected) {
            assertThat(v()).as(sql).isGreaterThan(before);
        } else {
            assertThat(v()).as(sql).isEqualTo(before);
        }
    }

    @Test
    void everyAvailabilityChangeBumpsTheVersion() {
        // bookings: create, move, cancel, override, delete
        long id = jdbc.queryForObject("INSERT INTO appointments (business_id, staff_id, service_id, appointment_date, "
                + "start_time, end_time, status) VALUES (?, ?, ?, ?, '09:00', '10:00', 'CONFIRMED') RETURNING id",
                Long.class, BIZ, STAFF, SERVICE, DAY);
        assertThat(v()).isPositive();
        bumps(true, "UPDATE appointments SET start_time = '09:30', end_time = '10:30' WHERE id = ?", id);
        bumps(true, "UPDATE appointments SET status = 'CANCELLED' WHERE id = ?", id);
        bumps(true, "UPDATE appointments SET override_applied = true WHERE id = ?", id);
        // not availability: reminders, payment, notes
        bumps(false, "UPDATE appointments SET reminder_sent = true, notes = 'x', payment_status = 'PAID' WHERE id = ?", id);
        bumps(true, "DELETE FROM appointments WHERE id = ?", id);

        // slot holds
        bumps(true, "INSERT INTO slot_holds (id, business_id, staff_id, service_ids, appointment_date, start_time, end_time, "
                + "holder_key, expires_at) VALUES (gen_random_uuid(), ?, ?, ?, ?, '11:00', '12:00', 'k', now() + interval '5 min')",
                BIZ, STAFF, String.valueOf(SERVICE), DAY);
        bumps(true, "DELETE FROM slot_holds WHERE business_id = ?", BIZ);

        // staff time off (business_id may be null: resolved through the staff member)
        bumps(true, "INSERT INTO time_off (staff_id, start_date, end_date) VALUES (?, ?, ?)", STAFF, DAY, DAY);
        bumps(true, "DELETE FROM time_off WHERE staff_id = ?", STAFF);
        bumps(true, "INSERT INTO shifts (business_id, staff_id, shift_date, start_time, end_time) VALUES (?, ?, ?, '09:00', '17:00')",
                BIZ, STAFF, DAY);
        bumps(true, "INSERT INTO staff_working_hours (staff_id, day_of_week, start_time, end_time) VALUES (?, 'MONDAY', '09:00', '18:00')",
                STAFF);
        bumps(true, "UPDATE staff_working_hours SET end_time = '17:00' WHERE staff_id = ?", STAFF);
        bumps(true, "UPDATE staff SET is_active = false WHERE id = ?", STAFF);

        // service length / padding / processing / parallel clients, and who performs it
        bumps(true, "UPDATE services SET duration = 45 WHERE id = ?", SERVICE);
        bumps(true, "UPDATE services SET padding_after = 10, processing_during = 5 WHERE id = ?", SERVICE);
        bumps(true, "UPDATE services SET parallel_clients = 2 WHERE id = ?", SERVICE);
        bumps(true, "INSERT INTO service_staff_assignments (service_id, staff_id) VALUES (?, ?)", SERVICE, STAFF);
        bumps(true, "DELETE FROM service_staff_assignments WHERE service_id = ?", SERVICE);

        // business hours, closures, booking policy
        bumps(true, "INSERT INTO business_hours (business_id, day_of_week, start_time, end_time) VALUES (?, 'MONDAY', '09:00', '20:00')",
                BIZ);
        bumps(true, "INSERT INTO business_hours_exceptions (business_id, start_date, end_date, is_closed) VALUES (?, ?, ?, true)",
                BIZ, DAY, DAY);
        bumps(true, "UPDATE businesses SET timezone = 'Asia/Baku' WHERE id = ?", BIZ);
        bumps(true, "UPDATE businesses SET min_booking_notice_minutes = 60 WHERE id = ?", BIZ);
        bumps(false, "UPDATE businesses SET name = 'Renamed' WHERE id = ?", BIZ);
    }

    @Test
    void cacheHitsUntilTheVersionMoves() {
        AtomicInteger computed = new AtomicInteger();
        TypeReference<List<String>> type = new TypeReference<>() {};
        java.util.function.Supplier<List<String>> compute = () -> {
            computed.incrementAndGet();
            return List.of("09:00", "09:30");
        };
        String key = "test:" + System.nanoTime();

        assertThat(cache.getOrCompute(BIZ, key, type, compute)).containsExactly("09:00", "09:30");
        assertThat(computed).hasValue(1);                 // miss
        assertThat(cache.getOrCompute(BIZ, key, type, compute)).containsExactly("09:00", "09:30");
        assertThat(computed).hasValue(1);                 // hit

        jdbc.update("INSERT INTO time_off (business_id, staff_id, start_date, end_date) VALUES (?, ?, ?, ?)",
                BIZ, STAFF, DAY, DAY);                    // any availability change...
        cache.getOrCompute(BIZ, key, type, compute);
        assertThat(computed).hasValue(2);                 // ...evicts: recomputed

        // another salon's change does not evict this one
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (42, 'Other', 'ACTIVE') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO business_hours (business_id, day_of_week, start_time, end_time) VALUES (42, 'MONDAY', '09:00', '20:00')");
        cache.getOrCompute(BIZ, key, type, compute);
        assertThat(computed).hasValue(2);
    }

    @Test
    void sameSlotBookedConcurrentlyGivesOneSuccessAndOne409() throws Exception {
        BookingAppointmentService bookings = new BookingAppointmentService(jdbc, new com.booksy.platform.audit.AuditLogService(jdbc), new ConsentFormService(jdbc, null));
        LocalDate day = DAY.plusDays(1);
        int threads = 2;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Object>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            Callable<Object> task = () -> {
                Appointment a = new Appointment();
                a.setBusinessId(BIZ);
                a.setStaffId(STAFF);
                a.setServiceId(SERVICE);
                a.setAppointmentDate(day);
                a.setStartTime(LocalTime.of(15, 0));
                a.setEndTime(LocalTime.of(16, 0));
                a.setStatus("CONFIRMED");
                a.setServiceName("Haircut");
                a.setClientName("Racer " + n);
                var req = new BookingAppointmentService.BookingRequestValues(null, LocalTime.of(15, 0),
                        LocalTime.of(16, 0), BigDecimal.TEN, null, null, null, null, "race-" + n + "-" + System.nanoTime());
                start.await();
                try {
                    return bookings.insertIfSlotFree(a, req, LocalDateTime.now());
                } catch (ResponseStatusException e) {
                    return e;
                }
            };
            results.add(pool.submit(task));
        }
        start.countDown();
        int ok = 0;
        int conflicts = 0;
        for (Future<Object> f : results) {
            Object r = f.get();
            if (r instanceof Long) ok++;
            else if (r instanceof ResponseStatusException e && e.getStatusCode() == HttpStatus.CONFLICT) conflicts++;
        }
        pool.shutdown();
        assertThat(ok).isEqualTo(1);
        assertThat(conflicts).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? "
                + "AND status <> 'CANCELLED'", Integer.class, STAFF, day)).isEqualTo(1);
    }

    @Test
    void clientListHasServerSideInsightsAndNamelessBookings() {
        long biz = 43;
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'List Biz', 'ACTIVE') ON CONFLICT (id) DO NOTHING", biz);
        jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (4301, ?, 'Leyla') ON CONFLICT (id) DO NOTHING", biz);
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (4310, ?, 'Colour', 80) ON CONFLICT (id) DO NOTHING", biz);
        long cid = jdbc.queryForObject("INSERT INTO clients (business_id, first_name, last_name, phone) "
                + "VALUES (?, 'Nərgiz', 'Əliyeva', '+994501112233') RETURNING id", Long.class, biz);
        LocalDate past = LocalDate.now().minusDays(10);
        LocalDate future = LocalDate.now().plusDays(5);
        // booked by client id only — no name typed (used to vanish from the list)
        String ins = "INSERT INTO appointments (business_id, staff_id, service_id, client_id, appointment_date, start_time, "
                + "end_time, status, price, service_name) VALUES (?, 4301, 4310, ?, ?, ?, ?, ?, ?, 'Colour')";
        jdbc.update(ins, biz, cid, past, LocalTime.of(10, 0), LocalTime.of(11, 0), "COMPLETED", new BigDecimal("80"));
        jdbc.update(ins, biz, cid, past.plusDays(1), LocalTime.of(10, 0), LocalTime.of(11, 0), "NO_SHOW", new BigDecimal("80"));
        jdbc.update(ins, biz, cid, future, LocalTime.of(12, 0), LocalTime.of(13, 0), "CONFIRMED", new BigDecimal("80"));
        // a walk-in with only a phone, no name, no record
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, client_phone, appointment_date, start_time, "
                + "end_time, status, price) VALUES (?, 4301, 4310, '+994559998877', ?, '15:00', '16:00', 'COMPLETED', 50)",
                biz, past);

        List<Map<String, Object>> rows = clients.listForBusiness(biz, PageBounds.of(null, null));
        Map<String, Object> nergiz = rows.stream().filter(r -> Long.valueOf(cid).equals(((Number) r.get("id")).longValue()))
                .findFirst().orElseThrow();
        assertThat(nergiz.get("firstName")).isEqualTo("Nərgiz");
        assertThat(((Number) nergiz.get("totalVisits")).intValue()).isEqualTo(1);
        assertThat(((Number) nergiz.get("noShowAppointments")).intValue()).isEqualTo(1);
        assertThat(((Number) nergiz.get("bookingCount")).intValue()).isEqualTo(3);
        assertThat(nergiz.get("nextVisitDate")).isEqualTo(future.toString());
        assertThat(nergiz.get("nextVisitTime")).isEqualTo("12:00");
        assertThat(nergiz.get("favouriteMaster")).isEqualTo("Leyla");
        assertThat(nergiz.get("favouriteService")).isEqualTo("Colour");
        assertThat(nergiz.get("lastVisitDate")).isEqualTo(past.toString());

        Map<String, Object> walkIn = rows.stream().filter(r -> "+994559998877".equals(r.get("phone")))
                .findFirst().orElseThrow();
        assertThat(walkIn.get("clientKey")).isEqualTo("p:+994559998877");
        assertThat(clients.visitsByKey(biz, "p:+994559998877")).hasSize(1);
        assertThat(clients.visitsByKey(biz, "c:" + cid)).hasSize(3);
        // the record is not listed twice (once from its bookings, once as "no bookings yet")
        assertThat(rows.stream().filter(r -> Long.valueOf(cid).equals(((Number) r.get("id")).longValue()))).hasSize(1);
    }
}
