package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The notification metrics must be valid Postgres and must not count test-account mail. */
@Testcontainers(disabledWithoutDocker = true)
class PlatformInsightsNotificationSqlTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void queriesRunAndSkipTestRoutedMail() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
        jdbc.execute("CREATE TABLE notification_log (id BIGSERIAL PRIMARY KEY, type VARCHAR(50), status VARCHAR(20), "
                + "error_message TEXT, routed_to VARCHAR(20), created_at TIMESTAMP DEFAULT now())");
        jdbc.update("INSERT INTO notification_log (type, status, routed_to) VALUES "
                + "('A','SENT',NULL),('A','SENT','test_sink'),('A','SUPPRESSED','test_suppressed'),('A','FAILED',NULL),('A','FAILED','test_sink')");
        List<Map<String, Object>> by = jdbc.queryForList(PlatformInsightsService.NOTIFICATIONS_24H_SQL);
        assertThat(by).extracting(r -> r.get("status")).containsExactlyInAnyOrder("SENT", "FAILED");
        assertThat(by).allSatisfy(r -> assertThat(((Number) r.get("n")).intValue()).isEqualTo(1));
        assertThat(jdbc.queryForList(PlatformInsightsService.NOTIFICATION_FAILURES_SQL)).hasSize(1);
    }

    @Test
    void sqlDoesNotSelectAnUngroupedColumn() {
        assertThat(PlatformInsightsService.NOTIFICATIONS_24H_SQL).startsWith("SELECT status, COUNT(*)")
                .contains("routed_to IS NULL").contains("GROUP BY status");
    }
}
