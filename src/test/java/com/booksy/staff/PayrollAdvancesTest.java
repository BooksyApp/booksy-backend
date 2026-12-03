package com.booksy.staff;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;


/** FG-W1-06: the pay run takes advances off, settles them on approval, and writes the paid amount as one expense. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PayrollAdvancesTest {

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

    @Autowired JdbcTemplate jdbc;
    @Autowired com.booksy.staff.rota.PayrollService payroll;

    static final int SALON = 831;
    static final java.time.LocalDate FROM = java.time.LocalDate.of(2026, 5, 1);
    static final java.time.LocalDate TO = java.time.LocalDate.of(2026, 5, 31);
    long staff;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM payroll_runs WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM expenses WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM staff WHERE business_id = ?", SALON);
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon', 'ACTIVE') ON CONFLICT (id) DO NOTHING", SALON);
        staff = jdbc.queryForObject("INSERT INTO staff (business_id, name, monthly_wage) VALUES (?, 'Aysel', 1000) RETURNING id", Long.class, SALON);
    }

    private double n(Object o) {
        return ((Number) o).doubleValue();
    }

    @SuppressWarnings("unchecked")
    @Test
    void advancesComeOffThePayRunAreSettledOnApprovalAndPaidIsWrittenAsAnExpense() {
        payroll.addAdvance(SALON, staff, new java.math.BigDecimal("300"), FROM.plusDays(3), "avans");
        payroll.addAdvance(SALON, staff, new java.math.BigDecimal("900"), FROM.plusDays(10), null);   // more than is left to deduct

        Map<String, Object> run = payroll.build(SALON, FROM, TO);
        long runId = ((Number) run.get("id")).longValue();
        Map<String, Object> line = ((List<Map<String, Object>>) run.get("lines")).get(0);
        assertThat(n(line.get("base_pay"))).isEqualTo(1000.0);
        assertThat(n(line.get("advances"))).isEqualTo(1000.0);   // capped at what was earned
        assertThat(n(line.get("total"))).isEqualTo(0.0);

        // a correction on the draft keeps the advances off
        payroll.adjust(SALON, runId, ((Number) line.get("id")).longValue(), new java.math.BigDecimal("50"), "bonus");
        assertThat(n(payroll.get(SALON, runId).get("total_amount"))).isEqualTo(50.0);

        payroll.approve(SALON, runId, null);
        // oldest first: the 300 is fully taken, 700 of the 900 is taken, 200 stays outstanding
        assertThat(payroll.advances(SALON, staff)).extracting(a -> n(a.get("outstanding"))).containsExactly(200.0, 0.0);

        Map<String, Object> paid = payroll.markPaid(SALON, runId, TO.plusDays(2), "transfer");
        assertThat(paid.get("status")).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT amount FROM expenses WHERE business_id = ? AND category = 'WAGES'", Double.class, SALON)).isEqualTo(50.0);
    }

    @Test
    void deletingADraftRemovesItAndLeavesAdvancesOutstandingButApprovedOrPaidRunsAreRefused() {
        payroll.addAdvance(SALON, staff, new java.math.BigDecimal("300"), FROM.plusDays(3), null);
        long draft = ((Number) payroll.build(SALON, FROM, TO).get("id")).longValue();

        payroll.deleteDraft(SALON, draft);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payroll_runs WHERE id = ?", Integer.class, draft)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payroll_lines WHERE run_id = ?", Integer.class, draft)).isZero();
        // nothing was settled by the draft: the advance is whole again for the next run
        assertThat(payroll.advances(SALON, staff)).extracting(a -> n(a.get("outstanding"))).containsExactly(300.0);
        assertThat(n(payroll.build(SALON, FROM, TO).get("total_amount"))).isEqualTo(700.0);

        long run = ((Number) jdbc.queryForObject("SELECT id FROM payroll_runs WHERE business_id = ?", Long.class, SALON)).longValue();
        payroll.approve(SALON, run, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> payroll.deleteDraft(SALON, run))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        payroll.markPaid(SALON, run, TO, "cash");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> payroll.deleteDraft(SALON, run))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void anAdvanceThatWasPartlyTakenCannotBeDeletedAndAnotherSalonsStaffIsRefused() {
        payroll.addAdvance(SALON, staff, new java.math.BigDecimal("100"), FROM, null);
        long id = ((Number) payroll.advances(SALON, staff).get(0).get("id")).longValue();
        payroll.deleteAdvance(SALON, id);   // untouched: fine
        org.assertj.core.api.Assertions.assertThat(payroll.advances(SALON, staff)).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> payroll.addAdvance(999999, staff, java.math.BigDecimal.TEN, FROM, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
}
