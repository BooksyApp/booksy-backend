package com.booksy.platform.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.growth.service.MarketingCampaignDispatcher;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.notification.service.MailBudgetService;

/** Daily email budget: transactional priority, marketing share, per-salon cap, test sink not counted. */
@Testcontainers(disabledWithoutDocker = true)
class MailBudgetCampaignTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    JdbcTemplate jdbc;
    MailBudgetService budget;
    MarketingCampaignDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("DROP TABLE IF EXISTS marketing_campaign_recipients, marketing_campaigns, clients, businesses, notification_log, platform_settings");
        jdbc.execute("CREATE TABLE platform_settings (key VARCHAR(100) PRIMARY KEY, value TEXT)");
        jdbc.execute("CREATE TABLE notification_log (id BIGSERIAL PRIMARY KEY, type VARCHAR(60), status VARCHAR(20), "
                + "routed_to VARCHAR(20), created_at TIMESTAMP NOT NULL DEFAULT now())");
        jdbc.execute("CREATE TABLE businesses (id BIGSERIAL PRIMARY KEY, name VARCHAR(100))");
        jdbc.execute("CREATE TABLE clients (id BIGSERIAL PRIMARY KEY, allow_marketing_emails BOOLEAN, allow_sms_notifications BOOLEAN)");
        jdbc.execute("CREATE TABLE marketing_campaigns (id BIGSERIAL PRIMARY KEY, business_id BIGINT, channel VARCHAR(10), subject VARCHAR(255), "
                + "body TEXT, status VARCHAR(20), scheduled_at TIMESTAMP, sent_at TIMESTAMP, updated_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE marketing_campaign_recipients (id BIGSERIAL PRIMARY KEY, campaign_id BIGINT, client_id BIGINT, "
                + "email VARCHAR(255), phone VARCHAR(50), status VARCHAR(20) DEFAULT 'QUEUED', error VARCHAR(500), sent_at TIMESTAMP)");
        budget = new MailBudgetService(jdbc, 300, 40, 50);
        PlatformMessageApi messages = mock(PlatformMessageApi.class);
        // Like the real sender: every accepted campaign mail is a notification_log row.
        when(messages.sendSalonCampaign(anyString(), anyLong(), anyString(), anyString(), anyString())).thenAnswer(i -> {
            log("MARKETING_CAMPAIGN", "PENDING", null);
            return true;
        });
        dispatcher = new MarketingCampaignDispatcher(jdbc, messages,
                new TransactionTemplate(new DataSourceTransactionManager(ds)), budget);
    }

    private void log(String type, String status, String routedTo) {
        jdbc.update("INSERT INTO notification_log (type, status, routed_to) VALUES (?, ?, ?)", type, status, routedTo);
    }

    private void logMany(int n, String type, String routedTo) {
        for (int i = 0; i < n; i++) log(type, "SENT", routedTo);
    }

    private long campaign(String salon, int recipients) {
        Long biz = jdbc.queryForObject("INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, salon);
        Long id = jdbc.queryForObject("INSERT INTO marketing_campaigns (business_id, channel, subject, body, status) "
                + "VALUES (?, 'EMAIL', 's', 'b', 'QUEUED') RETURNING id", Long.class, biz);
        for (int i = 0; i < recipients; i++) {
            Long c = jdbc.queryForObject("INSERT INTO clients (allow_marketing_emails) VALUES (TRUE) RETURNING id", Long.class);
            jdbc.update("INSERT INTO marketing_campaign_recipients (campaign_id, client_id, email) VALUES (?,?,?)", id, c, "c" + i + "@x.test");
        }
        return id;
    }

    private int count(long campaignId, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM marketing_campaign_recipients WHERE campaign_id = ? AND status = ?",
                Integer.class, campaignId, status);
    }

    private void drain() {
        while (dispatcher.sendBatch() > 0) { /* until nothing more may go out */ }
    }

    @Test
    void transactionalDoesNotCountAgainstMarketingShareButMarketingStopsAtShare() {
        logMany(120, "MARKETING_CAMPAIGN", null);          // 40% of 300 used up
        assertThat(budget.marketingRemainingToday()).isZero();
        // Transactional mail is not gated by anything here: it simply is not subject to the check,
        // and it does not shrink the marketing share until the whole day's limit is near.
        logMany(100, "BOOKING_CONFIRMATION", null);
        assertThat(budget.marketingRemainingToday()).isZero();
    }

    @Test
    void transactionalUsageLimitsMarketingToWhatIsLeftOfTheDay() {
        logMany(280, "BOOKING_CONFIRMATION", null);
        assertThat(budget.marketingRemainingToday()).isEqualTo(20);
        logMany(30, "BOOKING_REMINDER", null);
        assertThat(budget.marketingRemainingToday()).isZero();
    }

    @Test
    void campaignOverCapIsSplitAcrossDays() {
        long id = campaign("Salon A", 120);
        drain();
        assertThat(count(id, "SENT")).isEqualTo(50);          // salon cap
        assertThat(count(id, "QUEUED")).isEqualTo(70);
        assertThat(jdbc.queryForObject("SELECT status FROM marketing_campaigns WHERE id = ?", String.class, id)).isEqualTo("QUEUED");

        // "Tomorrow": yesterday's sends no longer count.
        jdbc.update("UPDATE marketing_campaign_recipients SET sent_at = sent_at - INTERVAL '1 day'");
        jdbc.update("UPDATE notification_log SET created_at = created_at - INTERVAL '1 day'");
        drain();
        assertThat(count(id, "SENT")).isEqualTo(100);
        jdbc.update("UPDATE marketing_campaign_recipients SET sent_at = sent_at - INTERVAL '1 day'");
        jdbc.update("UPDATE notification_log SET created_at = created_at - INTERVAL '1 day'");
        drain();
        assertThat(count(id, "SENT")).isEqualTo(120);
        dispatcher.closeFinished();
        assertThat(jdbc.queryForObject("SELECT status FROM marketing_campaigns WHERE id = ?", String.class, id)).isEqualTo("SENT");
    }

    @Test
    void platformMarketingShareCapsAllSalonsTogether() {
        long a = campaign("A", 50);
        long b = campaign("B", 50);
        long c = campaign("C", 50);
        long d = campaign("D", 50);   // 200 wanted, share allows 120
        drain();
        int sent = count(a, "SENT") + count(b, "SENT") + count(c, "SENT") + count(d, "SENT");
        assertThat(sent).isEqualTo(120);
        assertThat(budget.marketingRemainingToday()).isZero();
    }

    @Test
    void testSinkEmailsAreNotCounted() {
        logMany(100, "MARKETING_CAMPAIGN", "test_sink");
        logMany(100, "BOOKING_CONFIRMATION", "test_sink");
        log("MARKETING_CAMPAIGN", "SUPPRESSED", "test_suppressed");
        assertThat(budget.marketingRemainingToday()).isEqualTo(120);
    }
}
