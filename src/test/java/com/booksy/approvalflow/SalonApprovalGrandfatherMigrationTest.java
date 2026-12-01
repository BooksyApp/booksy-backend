package com.booksy.approvalflow;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** V430: every salon that existed before admin approval (the real ones included) stays usable and listed. */
@Testcontainers(disabledWithoutDocker = true)
class SalonApprovalGrandfatherMigrationTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    @Test
    void existingSalonsAreApprovedAndTheSwitchIsOn() {
        flyway("421").migrate();   // the last migration before V430 on the base branch
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.update("INSERT INTO businesses (name, status) VALUES ('Nails studio Malik', 'ACTIVE'), ('Old salon', 'ACTIVE')");

        flyway("430").migrate();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE approval_status <> 'APPROVED'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE approved_at IS NULL OR approval_mail_queued_at IS NULL",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT value FROM platform_settings WHERE key = 'business.approval_required'", String.class))
                .isEqualTo("true");
    }
}
